package ankka.gcp.google

import ankka.gcp.plan.{Binding, BucketSettings, Condition, Policy}
import com.fasterxml.jackson.databind.node.{JsonNodeFactory, ObjectNode}
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}

import scala.jdk.CollectionConverters.*

/** Google Cloud's JSON, to and from what the provider decides with. Reaches nothing. */
private[google] object Wire:

  val mapper: ObjectMapper = ObjectMapper()
  def obj(): ObjectNode    = JsonNodeFactory.instance.objectNode()

  // ── a bucket ──────────────────────────────────────────────────────────────

  /** What a browser may ask of a bucket from an admitted origin: as ankka sets on its own store. */
  private val CorsMethods = Vector("GET", "PUT", "HEAD")
  private val CorsMaxAge  = 3600

  /**
   * Cloud Storage holds a preflight's request headers to this list, as well as naming what a page
   * may read of an answer. Its documentation promises nothing of `*`, so what a browser's S3 client
   * sends is named beside it.
   */
  private val CorsHeaders = Vector(
    "ETag",
    "Content-Type",
    "Content-Length",
    "Content-MD5",
    "Range",
    "Authorization",
    "x-amz-date",
    "x-amz-content-sha256",
    "x-amz-security-token",
    "x-amz-user-agent",
    "x-amz-checksum-crc32",
    "x-amz-sdk-checksum-algorithm",
    "*"
  )

  /** A value no request asks for, so that what was read differs from it and is set. */
  private val Other = "(other)"

  def bucket(settings: BucketSettings): ObjectNode =
    val body = obj()
    body.putObject("versioning").put("enabled", settings.versioning)
    body
      .putObject("softDeletePolicy")
      .put("retentionDurationSeconds", settings.softDeleteSeconds.toString)
    val cors = body.putArray("cors")
    if settings.corsOrigins.nonEmpty then
      val rule    = cors.addObject()
      val origins = rule.putArray("origin")
      settings.corsOrigins.foreach(origins.add(_))
      val methods = rule.putArray("method")
      CorsMethods.foreach(methods.add(_))
      val headers = rule.putArray("responseHeader")
      CorsHeaders.foreach(headers.add(_))
      rule.put("maxAgeSeconds", CorsMaxAge): Unit
    val rules = body.putObject("lifecycle").putArray("rule")
    settings.noncurrentVersionDays.foreach { days =>
      val rule = rules.addObject()
      rule.putObject("action").put("type", "Delete")
      rule.putObject("condition").put("daysSinceNoncurrentTime", days)
    }
    settings.kmsKey match
      case Some(key) => body.putObject("encryption").put("defaultKmsKeyName", key): Unit
      case None      => body.putObject("encryption").putNull("defaultKmsKeyName"): Unit
    val access = body.putObject("iamConfiguration")
    access.putObject("uniformBucketLevelAccess").put("enabled", settings.uniformAccess)
    access.put("publicAccessPrevention", if settings.public then "inherited" else "enforced")
    val labels = body.putObject("labels")
    settings.labels.foreach((k, v) => labels.put(k, v))
    body

  def bucket(node: JsonNode): BucketSettings =
    BucketSettings(
      location = node.path("location").asText,
      versioning = node.at("/versioning/enabled").asBoolean(false),
      softDeleteSeconds = node.at("/softDeletePolicy/retentionDurationSeconds").asLong(0L),
      corsOrigins = corsOf(node.path("cors")),
      noncurrentVersionDays = noncurrentOf(node.at("/lifecycle/rule")),
      kmsKey = Option(node.at("/encryption/defaultKmsKeyName").asText("")).filter(_.nonEmpty),
      public = node.at("/iamConfiguration/publicAccessPrevention").asText != "enforced",
      // Labels an administrator puts beside the provider's are the administrator's.
      labels = node
        .path("labels")
        .properties
        .asScala
        .map(e => e.getKey -> e.getValue.asText)
        .filter(_._1.startsWith("ankka-"))
        .toMap,
      uniformAccess = node.at("/iamConfiguration/uniformBucketLevelAccess/enabled").asBoolean(false)
    )

  private def texts(node: JsonNode): Vector[String] = node.elements.asScala.map(_.asText).toVector

  private def corsOf(rules: JsonNode): Vector[String] =
    if rules.isMissingNode || rules.isEmpty then Vector.empty
    else
      val rule = rules.get(0)
      val ours = rules.size == 1 && texts(rule.path("method")).toSet == CorsMethods.toSet &&
        texts(rule.path("responseHeader")).toSet == CorsHeaders.toSet &&
        rule.path("maxAgeSeconds").asInt == CorsMaxAge
      if ours then texts(rule.path("origin")) else Vector(Other)

  private def noncurrentOf(rules: JsonNode): Option[Int] =
    if rules.isMissingNode || rules.isEmpty then None
    else
      val rule      = rules.get(0)
      val condition = rule.path("condition")
      val ours      = rules.size == 1 && rule.at("/action/type").asText == "Delete" &&
        condition.size == 1 && condition.has("daysSinceNoncurrentTime")
      Some(if ours then condition.path("daysSinceNoncurrentTime").asInt else -1)

  // ── a policy ──────────────────────────────────────────────────────────────

  def policy(node: JsonNode): Policy = Policy(
    etag = node.path("etag").asText(""),
    bindings = node
      .path("bindings")
      .elements
      .asScala
      .map { b =>
        Binding(
          role = b.path("role").asText,
          members = texts(b.path("members")),
          condition = Option(b.get("condition")).map(c =>
            Condition(
              title = c.path("title").asText(""),
              expression = c.path("expression").asText(""),
              description = Option(c.get("description")).map(_.asText)
            )
          )
        )
      }
      .toVector
  )

  def policy(policy: Policy): ObjectNode =
    val body = obj()
    // Version 3 always: a policy with a condition set as any other would lose the condition.
    body.put("version", 3)
    if policy.etag.nonEmpty then body.put("etag", policy.etag): Unit
    val bindings = body.putArray("bindings")
    policy.bindings.foreach { b =>
      val binding = bindings.addObject()
      binding.put("role", b.role)
      val members = binding.putArray("members")
      b.members.foreach(members.add(_))
      b.condition.foreach { c =>
        val condition = binding.putObject("condition")
        condition.put("title", c.title)
        condition.put("expression", c.expression)
        c.description.foreach(condition.put("description", _))
      }
    }
    body

  // ── a refusal ─────────────────────────────────────────────────────────────

  private val NotYetMade =
    "(?is).*service account.*(does not exist|not found|is not valid|unknown).*".r
  private val KeyLimit =
    "(?is).*(limit|maximum|too many|exceed).*(hmac|key).*|.*(hmac|key).*(limit|maximum|too many|exceed).*".r
  private val RateReasons = Set("rateLimitExceeded", "userRateLimitExceeded", "quotaExceeded")

  /** Why a call failed, from its code and Google Cloud's own body. */
  def error(call: Call, code: Int, body: String): GoogleError =
    val error =
      scala.util.Try(mapper.readTree(body)).toOption.fold(obj(): JsonNode)(_.path("error"))
    val message = error.path("message").asText(s"Google Cloud answered HTTP $code")
    val reasons = error.path("errors").elements.asScala.map(_.path("reason").asText).toSet
    val status  = error.path("status").asText("")
    val making  =
      call == Call.CreateStorageKey || call == Call.ListStorageKeys || call == Call.GetServiceAccountPolicy ||
        call == Call.SetServiceAccountPolicy
    code match
      // A value was asked for, so nothing of the body goes any further.
      case _
          if call == Call.ReadSecret && code >= 400 && code < 500 && code != 429 && code != 408 =>
        GoogleError.Refused(s"Google Cloud refused to give a value of a secret (HTTP $code)")
      case _ if call == Call.CreateStorageKey && KeyLimit.matches(message) =>
        GoogleError.TooManyCredentials(message)
      case 429                                                                  => Wire.spent
      case 403 if reasons.exists(RateReasons) || status == "RESOURCE_EXHAUSTED" => Wire.spent
      case 408                                => Wire.overloaded(code)
      case c if c >= 500                      => Wire.overloaded(c)
      case 404 if making                      => Wire.justMade
      case 400 if NotYetMade.matches(message) => Wire.justMade
      case 404                                => GoogleError.NotFound(message)
      case 412 if message.toLowerCase.contains("public access prevention") =>
        GoogleError.Refused(message)
      case 409 | 412 =>
        GoogleError.AlreadyExists("Google Cloud, where something else made or changed it meanwhile")
      case _ => GoogleError.Refused(message)

  val justMade: GoogleError =
    GoogleError.NotYet("Google Cloud, which does not yet know a service account made a moment ago")
  val spent: GoogleError =
    GoogleError.Unavailable("Google Cloud, which says a quota of calls is spent")
  def overloaded(code: Int): GoogleError =
    GoogleError.Unavailable(s"Google Cloud, which says it is overloaded (HTTP $code)")
  val unreachable: GoogleError =
    GoogleError.Unavailable("Google Cloud, which cannot be reached")
