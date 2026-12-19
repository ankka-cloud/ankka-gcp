package ankka.gcp.google

import ankka.gcp.google.GoogleCloud.{BucketRead, NewStorageKey}
import ankka.gcp.names.Roles
import ankka.gcp.plan.{BucketSettings, Policy, ServiceAccount, StorageKey}
import com.fasterxml.jackson.databind.JsonNode
import com.google.auth.oauth2.GoogleCredentials

import java.net.URI
import java.net.URLEncoder
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Duration, Instant}
import java.util.Base64
import scala.jdk.CollectionConverters.*

/**
 * Google Cloud by its JSON interfaces, as whatever identity the process runs under: on GKE, the one
 * its ServiceAccount is bound to.
 *
 * @param token
 *   an access token for that identity; the default asks the metadata server and keeps one until it
 *   is about to expire
 */
final class RestGoogleCloud(
    account: String,
    token: () => String = RestGoogleCloud.applicationDefault(),
    send: HttpRequest => HttpResponse[String] = RestGoogleCloud.client()
) extends GoogleCloud:

  private val Storage   = "https://storage.googleapis.com/storage/v1"
  private val Iam       = "https://iam.googleapis.com/v1"
  private val Resources = "https://cloudresourcemanager.googleapis.com/v3"
  private val Secrets   = "https://secretmanager.googleapis.com/v1"
  private val Kms       = "https://cloudkms.googleapis.com/v1"

  private val project = part(account)

  // ── the project ───────────────────────────────────────────────────────────

  def projectNumber(): Answer[Long] =
    call(Call.GetProject, s"$Resources/projects/$project")
      .map(_.path("name").asText.stripPrefix("projects/").toLong)

  def projectPolicy(): Answer[Policy] =
    call(Call.GetProjectPolicy, s"$Resources/projects/$project:getIamPolicy", Some(atVersion3))
      .map(Wire.policy)

  def setProjectPolicy(policy: Policy): Answer[Unit] =
    call(
      Call.SetProjectPolicy,
      s"$Resources/projects/$project:setIamPolicy",
      Some(setting(policy))
    ).unit

  // ── service accounts and roles ────────────────────────────────────────────

  private def accountUrl(email: String) = s"$Iam/projects/$project/serviceAccounts/${part(email)}"

  def serviceAccount(email: String): Answer[Option[ServiceAccount]] =
    found(call(Call.GetServiceAccount, accountUrl(email)))
      .map(_.map(a => ServiceAccount(a.path("email").asText, a.path("description").asText(""))))

  def createServiceAccount(id: String, description: String): Answer[Unit] =
    val body = Wire.obj()
    body.put("accountId", id)
    body.putObject("serviceAccount").put("displayName", id).put("description", description)
    call(Call.CreateServiceAccount, s"$Iam/projects/$project/serviceAccounts", Some(body)).unit

  def serviceAccountPolicy(email: String): Answer[Policy] =
    call(
      Call.GetServiceAccountPolicy,
      s"${accountUrl(email)}:getIamPolicy?options.requestedPolicyVersion=3",
      Some(Wire.obj())
    ).map(Wire.policy)

  def setServiceAccountPolicy(email: String, policy: Policy): Answer[Unit] =
    call(
      Call.SetServiceAccountPolicy,
      s"${accountUrl(email)}:setIamPolicy",
      Some(setting(policy))
    ).unit

  def hasRole(role: Roles.Custom): Answer[Boolean] =
    found(call(Call.GetRole, s"$Iam/projects/$project/roles/${role.id}"))
      .map(_.exists(!_.path("deleted").asBoolean(false)))

  def createRole(role: Roles.Custom): Answer[Unit] =
    val body = Wire.obj()
    body.put("roleId", role.id)
    val made = body.putObject("role").put("title", role.title).put("stage", "GA")
    val list = made.putArray("includedPermissions")
    role.permissions.foreach(list.add(_))
    call(Call.CreateRole, s"$Iam/projects/$project/roles", Some(body)).unit

  // ── Cloud Storage ─────────────────────────────────────────────────────────

  private def bucketUrl(name: String) = s"$Storage/b/${part(name)}"

  def bucket(name: String): Answer[BucketRead] =
    raw(Call.GetBucket, bucketUrl(name), None).flatMap { response =>
      response.statusCode match
        case 200 =>
          val node = Wire.mapper.readTree(response.body)
          Right(BucketRead.Held(node.path("projectNumber").asLong, Wire.bucket(node)))
        case 404  => Right(BucketRead.Absent)
        case code =>
          Wire.error(Call.GetBucket, code, response.body) match
            case GoogleError.Refused(reason) if code == 403 => Right(BucketRead.Forbidden(reason))
            case other                                      => Left(other)
    }

  def createBucket(name: String, settings: BucketSettings): Answer[Unit] =
    val body = Wire.bucket(settings)
    body.put("name", name)
    body.put("location", settings.location)
    // A new bucket has no key to take away, and an empty one is refused.
    if settings.kmsKey.isEmpty then body.remove("encryption"): Unit
    call(Call.CreateBucket, s"$Storage/b?project=$project", Some(body)).unit

  def changeBucket(name: String, settings: BucketSettings): Answer[Unit] =
    call(Call.ChangeBucket, bucketUrl(name), Some(Wire.bucket(settings))).unit

  def bucketPolicy(name: String): Answer[Policy] =
    call(Call.GetBucketPolicy, s"${bucketUrl(name)}/iam?optionsRequestedPolicyVersion=3")
      .map(Wire.policy)

  def setBucketPolicy(name: String, policy: Policy): Answer[Unit] =
    call(Call.SetBucketPolicy, s"${bucketUrl(name)}/iam", Some(Wire.policy(policy))).unit

  def storageAgent(): Answer[String] =
    call(Call.GetStorageAgent, s"$Storage/projects/$project/serviceAccount")
      .map(_.path("email_address").asText)

  // ── storage credentials ───────────────────────────────────────────────────

  private val keysUrl = s"$Storage/projects/$project/hmacKeys"

  private def keyOf(node: JsonNode) = StorageKey(
    id = node.path("accessId").asText,
    madeAt = Instant.parse(node.path("timeCreated").asText),
    active = node.path("state").asText == "ACTIVE"
  )

  def storageKeys(identity: String): Answer[Vector[StorageKey]] =
    @annotation.tailrec
    def pages(from: Option[String], read: Vector[StorageKey]): Answer[Vector[StorageKey]] =
      val page = from.fold("")(t => s"&pageToken=${part(t)}")
      call(Call.ListStorageKeys, s"$keysUrl?serviceAccountEmail=${part(identity)}$page") match
        case Left(error) => Left(error)
        case Right(node) =>
          val all = read ++ node.path("items").elements.asScala.map(keyOf)
          Option(node.path("nextPageToken").asText("")).filter(_.nonEmpty) match
            case None => Right(all)
            case more => pages(more, all)
    pages(None, Vector.empty)

  def createStorageKey(identity: String): Answer[NewStorageKey] =
    call(
      Call.CreateStorageKey,
      s"$keysUrl?serviceAccountEmail=${part(identity)}",
      Some(Wire.obj())
    ).map(n => NewStorageKey(keyOf(n.path("metadata")), SecretBytes.of(n.path("secret").asText)))

  def deactivateStorageKey(id: String): Answer[Unit] =
    call(
      Call.DeactivateStorageKey,
      s"$keysUrl/${part(id)}",
      Some(Wire.obj().put("state", "INACTIVE"))
    ).unit

  // ── Secret Manager and Cloud KMS ──────────────────────────────────────────

  def secretValue(id: String): Answer[Option[SecretBytes]] =
    raw(
      Call.ReadSecret,
      s"$Secrets/projects/$project/secrets/${part(id)}/versions/latest:access",
      None
    )
      .flatMap { response =>
        response.statusCode match
          case 200 =>
            val data = Wire.mapper.readTree(response.body).at("/payload/data").asText("")
            Right(Some(SecretBytes(Base64.getDecoder.decode(data))))
          case 404 => Right(None)
          // The latest version is disabled or destroyed: there is no value to write.
          case 400 if response.body.contains("FAILED_PRECONDITION") => Right(None)
          case code => Left(Wire.error(Call.ReadSecret, code, ""))
      }

  // A key's name is a path, held to its form when the request was read.
  def keyPolicy(key: String): Answer[Policy] =
    call(Call.GetKeyPolicy, s"$Kms/$key:getIamPolicy?options.requestedPolicyVersion=3").map(
      Wire.policy
    )

  def setKeyPolicy(key: String, policy: Policy): Answer[Unit] =
    call(Call.SetKeyPolicy, s"$Kms/$key:setIamPolicy", Some(setting(policy))).unit

  // ── a call ────────────────────────────────────────────────────────────────

  private def atVersion3 =
    val body = Wire.obj()
    body.putObject("options").put("requestedPolicyVersion", 3)
    body

  private def setting(policy: Policy) =
    val body = Wire.obj()
    body.set[JsonNode]("policy", Wire.policy(policy))
    body

  private def part(text: String): String = URLEncoder.encode(text, UTF_8).replace("+", "%20")

  extension (answer: Answer[JsonNode]) private def unit: Answer[Unit] = answer.map(_ => ())

  private def found(answer: Answer[JsonNode]): Answer[Option[JsonNode]] = answer match
    case Left(GoogleError.NotFound(_)) => Right(None)
    case other                         => other.map(Some(_))

  private def call(call: Call, url: String, body: Option[JsonNode] = None): Answer[JsonNode] =
    raw(call, url, body).flatMap { response =>
      if response.statusCode / 100 == 2 then
        Right(if response.body.isBlank then Wire.obj() else Wire.mapper.readTree(response.body))
      else Left(Wire.error(call, response.statusCode, response.body))
    }

  private def raw(
      call: Call,
      url: String,
      body: Option[JsonNode]
  ): Answer[HttpResponse[String]] =
    try
      val content = body.fold(HttpRequest.BodyPublishers.noBody)(b =>
        HttpRequest.BodyPublishers.ofString(Wire.mapper.writeValueAsString(b))
      )
      Right(
        send(
          HttpRequest
            .newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", s"Bearer ${token()}")
            .header("Content-Type", "application/json")
            .method(call.method, content)
            .build()
        )
      )
    catch case _: java.io.IOException => Left(Wire.unreachable)

object RestGoogleCloud:

  private def client(): HttpRequest => HttpResponse[String] =
    val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    request => http.send(request, HttpResponse.BodyHandlers.ofString())

  private def applicationDefault(): () => String =
    lazy val credentials = GoogleCredentials
      .getApplicationDefault()
      .createScoped("https://www.googleapis.com/auth/cloud-platform")
    () =>
      credentials.refreshIfExpired()
      credentials.getAccessToken.getTokenValue
