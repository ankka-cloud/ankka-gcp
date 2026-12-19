package ankka.gcp.features

import ankka.gcp.google.RestGoogleCloud
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}
import com.google.auth.oauth2.GoogleCredentials

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.format.DateTimeFormatter
import java.time.{Duration, Instant, ZoneOffset}
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/**
 * A real Google Cloud project, read and acted in by whoever runs the suite, as themselves, as any
 * service account the provider made, as the holder of a storage credential, or as nobody.
 */
final class CloudAccount(val id: String):
  import CloudAccount.*

  private lazy val credentials = GoogleCredentials
    .getApplicationDefault()
    .createScoped("https://www.googleapis.com/auth/cloud-platform")

  /** The runner's own token. */
  def token: String = synchronized {
    credentials.refreshIfExpired()
    credentials.getAccessToken.getTokenValue
  }

  /** The project as the provider's own client reads it, but as the runner. */
  lazy val google: RestGoogleCloud = RestGoogleCloud(id, () => token)

  final case class Answer(code: Int, text: String, headers: Map[String, String]):
    def ok: Boolean    = code / 100 == 2
    def json: JsonNode = mapper.readTree(if text.isBlank then "{}" else text)

    /**
     * Done, or refused for want of a right. Anything else is neither, and no check may read it so.
     */
    def allowed: Boolean =
      if ok || code == 404 || code == 409 then true
      else if code == 401 || code == 403 then false
      else throw IllegalStateException(s"HTTP $code: ${text.take(300)}")

  def send(
      method: String,
      url: String,
      body: String = "",
      headers: Map[String, String] = Map.empty
  ): Answer =
    val request = HttpRequest
      .newBuilder(URI.create(url))
      .timeout(Duration.ofSeconds(60))
      .method(
        method,
        if body.isEmpty then HttpRequest.BodyPublishers.noBody
        else HttpRequest.BodyPublishers.ofString(body)
      )
    headers.foreach((k, v) => request.header(k, v))
    val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    Answer(
      response.statusCode,
      response.body,
      response.headers.map.asScala.map((k, v) => k.toLowerCase -> v.get(0)).toMap
    )

  def as(bearer: String)(method: String, url: String, body: Option[JsonNode] = None): Answer =
    send(
      method,
      url,
      body.fold("")(mapper.writeValueAsString),
      Map("Authorization" -> s"Bearer $bearer", "Content-Type" -> "application/json")
    )

  def runner(method: String, url: String, body: Option[JsonNode] = None): Answer =
    val answer = as(token)(method, url, body)
    if !answer.ok then
      throw IllegalStateException(s"$method $url: HTTP ${answer.code} ${answer.text.take(500)}")
    answer

  // ── as a service account ──────────────────────────────────────────────────

  private val tokens = mutable.Map.empty[String, String]

  def impersonating(bearer: String, email: String): Answer =
    as(bearer)(
      "POST",
      s"https://iamcredentials.googleapis.com/v1/projects/-/serviceAccounts/$email:generateAccessToken",
      Some(obj(_.putArray("scope").add("https://www.googleapis.com/auth/cloud-platform")))
    )

  /** A token for an account, which may have been made a moment ago. */
  def tokenOf(email: String): String = tokens.synchronized {
    tokens.getOrElseUpdate(
      email, {
        val deadline = Instant.now().plus(World.ChangedPolicy)
        var answer   = impersonating(token, email)
        while !answer.ok && Instant.now().isBefore(deadline) do
          Thread.sleep(5000)
          answer = impersonating(token, email)
        if !answer.ok then throw IllegalStateException(s"cannot act as $email: HTTP ${answer.code}")
        answer.json.path("accessToken").asText
      }
    )
  }

  // ── Cloud Storage, as a service reaches it ────────────────────────────────

  /** A request of Cloud Storage's S3 interface, by whoever. */
  def store(
      by: Caller,
      method: String,
      path: String,
      query: String = "",
      body: String = ""
  ): Answer =
    val url     = s"https://$StorageHost$path${if query.isEmpty then "" else s"?$query"}"
    val headers = by match
      case Caller.Anyone               => Map.empty[String, String]
      case Caller.Identity(email)      => Map("Authorization" -> s"Bearer ${tokenOf(email)}")
      case Caller.Signed(access, hmac) => sign(access, hmac, method, path, query, body)
    send(method, url, body, headers)

  /** Signature Version 4, for the region `auto` the provider answers with. */
  private def sign(
      access: String,
      secret: String,
      method: String,
      path: String,
      query: String,
      body: String
  ): Map[String, String] =
    val now     = Instant.now().atZone(ZoneOffset.UTC)
    val stamp   = now.format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))
    val day     = stamp.take(8)
    val digest  = hex(MessageDigest.getInstance("SHA-256").digest(body.getBytes(UTF_8)))
    val signed  = "host;x-amz-content-sha256;x-amz-date"
    val request = Vector(
      method,
      path,
      query,
      s"host:$StorageHost",
      s"x-amz-content-sha256:$digest",
      s"x-amz-date:$stamp",
      "",
      signed,
      digest
    ).mkString("\n")
    val scope = s"$day/auto/s3/aws4_request"
    val text  = Vector(
      "AWS4-HMAC-SHA256",
      stamp,
      scope,
      hex(MessageDigest.getInstance("SHA-256").digest(request.getBytes(UTF_8)))
    ).mkString("\n")
    val key = Vector(day, "auto", "s3", "aws4_request")
      .foldLeft(s"AWS4$secret".getBytes(UTF_8))((k, part) => hmac(k, part))
    Map(
      "x-amz-date"           -> stamp,
      "x-amz-content-sha256" -> digest,
      "Authorization"        ->
        s"AWS4-HMAC-SHA256 Credential=$access/$scope, SignedHeaders=$signed, Signature=${hex(hmac(key, text))}"
    )

  private def hmac(key: Array[Byte], text: String): Array[Byte] =
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    mac.doFinal(text.getBytes(UTF_8))
  private def hex(bytes: Array[Byte]): String = bytes.map(b => f"${b & 0xff}%02x").mkString

  // ── the account's own log ─────────────────────────────────────────────────

  /** The administrative calls a principal has made since a moment, every page of them. */
  def callsOf(principal: String, since: Instant): Vector[JsonNode] =
    @annotation.tailrec
    def pages(from: Option[String], read: Vector[JsonNode]): Vector[JsonNode] =
      val body = obj { b =>
        b.putArray("resourceNames").add(s"projects/$id")
        b.put("pageSize", 1000)
        from.foreach(b.put("pageToken", _))
        b.put(
          "filter",
          s"""logName:"cloudaudit.googleapis.com" AND timestamp>="$since" AND protoPayload.authenticationInfo.principalEmail="$principal""""
        )
      }
      val page =
        runner("POST", "https://logging.googleapis.com/v2/entries:list", Some(body)).json
      val all = read ++ page.path("entries").elements.asScala
      Option(page.path("nextPageToken").asText("")).filter(_.nonEmpty) match
        case None => all
        case more => pages(more, all)
    pages(None, Vector.empty)

object CloudAccount:
  val mapper: ObjectMapper = ObjectMapper()
  private val http         = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
  val StorageHost: String  = "storage.googleapis.com"

  def obj(fill: ObjectNode => Any): ObjectNode =
    val node = mapper.createObjectNode()
    fill(node)
    node
