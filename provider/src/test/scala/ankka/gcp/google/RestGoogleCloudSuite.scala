package ankka.gcp.google

import ankka.gcp.google.GoogleCloud.BucketRead
import ankka.gcp.names.Roles
import ankka.gcp.plan.{Binding, BucketSettings, Condition, Policy}
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}

import java.net.URI
import java.net.http.{HttpClient, HttpHeaders, HttpRequest, HttpResponse}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.Flow
import java.util.{Base64, Optional}
import scala.collection.mutable

/**
 * What is sent to Google Cloud and how its answers are read, over a transport that answers as told.
 */
class RestGoogleCloudSuite extends munit.FunSuite:

  private val mapper = ObjectMapper()

  private final case class Sent(method: String, uri: String, body: JsonNode, bearer: String)

  private final class Told(answers: (Int, String)*):
    val sent: mutable.ArrayBuffer[Sent] = mutable.ArrayBuffer.empty
    private val left                    = answers.iterator
    val google: RestGoogleCloud         = RestGoogleCloud("acme-test", () => "a-token", answer)

    private def answer(request: HttpRequest): HttpResponse[String] =
      val body = request.bodyPublisher.map(read).orElse("")
      sent += Sent(
        request.method,
        request.uri.toString,
        if body.isEmpty then mapper.createObjectNode() else mapper.readTree(body),
        request.headers.firstValue("Authorization").orElse("")
      )
      val (code, text) = left.next()
      if code == 0 then throw java.io.IOException("no route")
      Response(request, code, text)

  private def read(publisher: HttpRequest.BodyPublisher): String =
    val text = StringBuilder()
    publisher.subscribe(new Flow.Subscriber[ByteBuffer]:
      def onSubscribe(s: Flow.Subscription): Unit = s.request(Long.MaxValue)
      def onNext(b: ByteBuffer): Unit             = text.append(UTF_8.decode(b)): Unit
      def onError(e: Throwable): Unit             = throw e
      def onComplete(): Unit                      = ())
    text.toString

  private final class Response(asked: HttpRequest, code: Int, text: String)
      extends HttpResponse[String]:
    def statusCode: Int             = code
    def body: String                = text
    def request: HttpRequest        = asked
    def uri: URI                    = asked.uri
    def version: HttpClient.Version = HttpClient.Version.HTTP_2
    def headers: HttpHeaders        = HttpHeaders.of(java.util.Map.of(), (_, _) => true)
    def previousResponse: Optional[HttpResponse[String]] = Optional.empty
    def sslSession: Optional[javax.net.ssl.SSLSession]   = Optional.empty

  private def refusal(code: Int, message: String, status: String = "", reason: String = "") =
    code -> s"""{"error":{"code":$code,"message":"$message","status":"$status","errors":[{"reason":"$reason"}]}}"""

  private val full = BucketSettings(
    location = "EUROPE-WEST2",
    versioning = true,
    softDeleteSeconds = 604800,
    corsOrigins = Vector("https://a.test"),
    noncurrentVersionDays = Some(30),
    kmsKey = Some("projects/p/locations/l/keyRings/r/cryptoKeys/k"),
    public = false,
    labels = Map("ankka-project" -> "shop", "ankka-service" -> "")
  )
  private val bare = full.copy(
    versioning = false,
    softDeleteSeconds = 0,
    corsOrigins = Vector.empty,
    noncurrentVersionDays = None,
    kmsKey = None,
    public = true
  )

  test("a bucket is made in the project with everything asked, and reads back as it was made") {
    for settings <- Vector(full, bare) do
      val making = Told(200 -> "{}")
      assertEquals(making.google.createBucket("b", settings), Right(()))
      val sent = making.sent.head
      assertEquals(sent.method, "POST")
      assertEquals(sent.uri, "https://storage.googleapis.com/storage/v1/b?project=acme-test")
      assertEquals(sent.bearer, "Bearer a-token")
      assertEquals(sent.body.path("name").asText, "b")
      assertEquals(
        sent.body.at("/iamConfiguration/publicAccessPrevention").asText,
        if settings.public then "inherited" else "enforced"
      )
      assert(sent.body.at("/iamConfiguration/uniformBucketLevelAccess/enabled").asBoolean)
      assertEquals(sent.body.has("encryption"), settings.kmsKey.isDefined)

      val held = sent.body.deepCopy[com.fasterxml.jackson.databind.node.ObjectNode]()
      held.put("projectNumber", "42")
      held.withObject("/labels").put("an-administrators", "own")
      assertEquals(
        Told(200 -> held.toString).google.bucket("b"),
        Right(BucketRead.Held(42, settings))
      )
  }

  test("a change takes away what is no longer asked, and never names a location") {
    val changing = Told(200 -> "{}")
    changing.google.changeBucket("b", bare)
    val sent = changing.sent.head
    assertEquals(sent.method, "PATCH")
    assert(sent.body.at("/encryption/defaultKmsKeyName").isNull)
    assertEquals(sent.body.at("/cors").size, 0)
    assertEquals(sent.body.at("/lifecycle/rule").size, 0)
    assert(!sent.body.has("location"))
  }

  test("a bucket that differs in what no request asks reads as different") {
    def read(json: String) = Told(200 -> json).google.bucket("b") match
      case Right(BucketRead.Held(_, settings)) => settings
      case other                               => fail(s"$other")
    val lenient = read("""{"location":"EU","projectNumber":"1"}""")
    assertEquals(lenient.uniformAccess, false)
    assertEquals(lenient.public, true)
    val odd = read(
      """{"cors":[{"origin":["*"],"method":["*"]}],"lifecycle":{"rule":[{"action":{"type":"Delete"},"condition":{"age":3}}]}}"""
    )
    assertNotEquals(odd.corsOrigins, Vector("*"))
    assert(odd.noncurrentVersionDays.exists(_ < 0))
  }

  test("a name that is free, and one another customer holds") {
    assertEquals(Told(refusal(404, "Not Found")).google.bucket("b"), Right(BucketRead.Absent))
    assertEquals(
      Told(refusal(403, "no access to the bucket")).google.bucket("b"),
      Right(BucketRead.Forbidden("no access to the bucket"))
    )
    assert(Told(refusal(403, "slow down", reason = "rateLimitExceeded")).google.bucket("b").isLeft)
  }

  test("a policy keeps its conditions and its etag, and is always set as version 3") {
    val policy = Policy(
      "abc=",
      Vector(
        Binding("roles/a", Vector("user:x")),
        Binding("roles/b", Vector("user:y"), Some(Condition("t", "e", Some("d"))))
      )
    )
    val google = Told(200 -> "{}", 200 -> "{}", 200 -> "{}")
    google.google.setProjectPolicy(policy)
    google.google.setBucketPolicy("b", policy)
    val sent = google.sent(0).body.path("policy")
    assertEquals(sent.path("version").asInt, 3)
    // A bucket's policy is the body itself; a project's is under `policy`.
    assertEquals(google.sent(1).body, sent)
    assertEquals(Told(200 -> sent.toString).google.projectPolicy(), Right(policy))
    val reading = Told(200 -> "{}")
    reading.google.projectPolicy()
    assertEquals(reading.sent.head.body.at("/options/requestedPolicyVersion").asInt, 3)
  }

  test("storage credentials are read over every page") {
    def item(id: String, state: String) =
      s"""{"accessId":"$id","timeCreated":"2026-12-19T10:00:00.123Z","state":"$state"}"""
    val google = Told(
      200 -> s"""{"items":[${item("a", "ACTIVE")}],"nextPageToken":"n+1"}""",
      200 -> s"""{"items":[${item("b", "INACTIVE")}]}"""
    )
    val keys = google.google.storageKeys("who@x").toOption.get
    assertEquals(keys.map(k => k.id -> k.active), Vector("a" -> true, "b" -> false))
    assert(google.sent(0).uri.endsWith("hmacKeys?serviceAccountEmail=who%40x"))
    assert(google.sent(1).uri.endsWith("&pageToken=n%2B1"))
  }

  test("a storage credential is made with its secret, and ended by being made inactive") {
    val google = Told(
      200 -> """{"metadata":{"accessId":"a","timeCreated":"2026-12-19T10:00:00Z","state":"ACTIVE"},"secret":"s3cret"}""",
      200 -> "{}"
    )
    val made = google.google.createStorageKey("who@x").toOption.get
    assertEquals(String(made.secret.bytes, UTF_8), "s3cret")
    assert(!made.toString.contains("s3cret"))
    google.google.deactivateStorageKey("a")
    assertEquals(google.sent(1).method, "PUT")
    assertEquals(google.sent(1).body.toString, """{"state":"INACTIVE"}""")
  }

  test("a secret's latest value, or none when there is none to have") {
    val value = Base64.getEncoder.encodeToString("v".getBytes)
    val read  = Told(200 -> s"""{"payload":{"data":"$value"}}""").google.secretValue("p_x")
    assertEquals(read.toOption.flatten.map(v => String(v.bytes)), Some("v"))
    for none <- Vector(
        refusal(404, "not found"),
        refusal(400, "is in DISABLED state", "FAILED_PRECONDITION")
      )
    do assertEquals(Told(none).google.secretValue("p_x").map(_.isEmpty), Right(true))
  }

  test("a refusal to give a value says nothing of what was answered") {
    val refused = Told(refusal(403, "a-value-in-a-message")).google.secretValue("p_x")
    assert(refused.isLeft)
    assert(!refused.toString.contains("a-value-in-a-message"))
  }

  test("what Google Cloud cannot do now is told from what it will not do") {
    def asked(answer: (Int, String)) = Told(answer).google.createBucket("b", full).left.toOption.get
    import GoogleError.*
    assertEquals(asked(0 -> ""), Wire.unreachable)
    assert(asked(refusal(503, "busy")).isInstanceOf[Unavailable])
    assertEquals(asked(refusal(429, "slow down")), Wire.spent)
    assertEquals(asked(refusal(403, "quota", reason = "rateLimitExceeded")), Wire.spent)
    assertEquals(asked(refusal(403, "no permission")), Refused("no permission"))
    assertEquals(asked(refusal(400, "bad location")), Refused("bad location"))
    assert(asked(refusal(409, "taken")).isInstanceOf[AlreadyExists])
    assertEquals(asked(502 -> "<html>not json</html>").toString.contains("html"), false)
  }

  test("a service account made a moment ago is waited for") {
    val policy = Policy("e", Vector.empty)
    val unseen = "Service account ak-x@acme-test.iam.gserviceaccount.com does not exist."
    assertEquals(
      Told(refusal(400, unseen)).google.setBucketPolicy("b", policy),
      Left(Wire.justMade)
    )
    // Cloud Storage knows an account some seconds after IAM does, and says it is not found.
    val unfound = "Service Account 'who@x' not found."
    assertEquals(
      Told(refusal(404, unfound)).google.createStorageKey("who@x").left.toOption,
      Some(Wire.justMade)
    )
    assertEquals(
      Told(refusal(404, unfound)).google.storageKeys("who@x").left.toOption,
      Some(Wire.justMade)
    )
  }

  test("the limit of ten is known by Google Cloud's words for it") {
    val limit = refusal(400, "Service account HMAC key limit reached", reason = "invalid")
    assert(Told(limit).google.createStorageKey("who@x").left.exists {
      case GoogleError.TooManyCredentials(_) => true
      case _                                 => false
    })
  }

  test("a public grant that public access prevention refuses is a refusal, not a race") {
    val policy  = Policy("e", Vector.empty).granting(Roles.ObjectViewer, Roles.Anyone)
    val refused =
      refusal(412, "allUsers is not allowed since public access prevention is enforced.")
    assert(Told(refused).google.setBucketPolicy("b", policy).left.exists {
      case GoogleError.Refused(_) => true
      case _                      => false
    })
    assert(Told(refusal(412, "precondition")).google.setBucketPolicy("b", policy).left.exists {
      case GoogleError.AlreadyExists(_) => true
      case _                            => false
    })
  }

  test("a role that was deleted is a role there is not") {
    val google = Told(200 -> """{"name":"r","deleted":true}""", 200 -> """{"name":"r"}""")
    assertEquals(google.google.hasRole(Roles.SecretOwner), Right(false))
    assertEquals(google.google.hasRole(Roles.SecretOwner), Right(true))
  }
