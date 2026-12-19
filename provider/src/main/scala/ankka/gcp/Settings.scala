package ankka.gcp

import scala.concurrent.duration.{DurationInt, DurationLong, FiniteDuration}

/**
 * What an installation sets. All but the retry interval is ankka's, from the ConfigMap
 * `ankka-cloud` its `cloud-provider` component ships.
 *
 * @param kmsKey
 *   read so that the start-up line can say it; no decision uses it. A bucket's key and a wrapping
 *   key arrive in their requests.
 */
final case class Settings(
    provider: String,
    account: String,
    location: String,
    kmsKey: Option[String],
    rotationGrace: FiniteDuration,
    retryInterval: FiniteDuration,
    version: String
)

object Settings:

  /** The one cloud this provider is for, by the name ankka knows it. */
  val Provider: String = "gcp"

  val DefaultRotationGrace: FiniteDuration = 1.hour
  val DefaultRetryInterval: FiniteDuration = 5.minutes

  /** The settings, or why the provider does not start. */
  def read(variable: String => Option[String], version: String): Either[String, Settings] =
    def set(name: String): Option[String] = variable(name).map(_.trim).filter(_.nonEmpty)
    def required(name: String): Either[String, String] =
      set(name).toRight(s"$name is empty; the provider needs it")
    for
      _ <- set("GOOGLE_APPLICATION_CREDENTIALS")
        .toLeft(())
        .left
        .map(_ =>
          "GOOGLE_APPLICATION_CREDENTIALS is set; the provider takes no key file, it runs as its " +
            "workload identity"
        )
      named = set("ANKKA_CLOUD_PROVIDER").getOrElse("")
      _ <- Either.cond(
        named == Provider,
        (),
        s"ANKKA_CLOUD_PROVIDER is \"$named\"; this is the provider for \"$Provider\""
      )
      account  <- required("ANKKA_CLOUD_ACCOUNT")
      location <- required("ANKKA_CLOUD_LOCATION")
      grace    <- duration("ANKKA_CLOUD_ROTATION_GRACE", set, DefaultRotationGrace)
      retry    <- duration("ANKKA_GCP_RETRY_INTERVAL", set, DefaultRetryInterval)
    yield Settings(
      provider = named,
      account = account,
      location = location,
      kmsKey = set("ANKKA_CLOUD_KMS_KEY"),
      rotationGrace = grace,
      retryInterval = retry,
      version = s"ankka-gcp $version"
    )

  private val Duration = """(\d+)\s*([smh]?)""".r

  /** `30s`, `2m`, `1h` or a bare number of seconds, as ankka's `CloudSettings` reads them. */
  private def duration(
      name: String,
      set: String => Option[String],
      default: FiniteDuration
  ): Either[String, FiniteDuration] =
    set(name) match
      case None                        => Right(default)
      case Some(Duration(n, "h"))      => Right(n.toLong.hours)
      case Some(Duration(n, "m"))      => Right(n.toLong.minutes)
      case Some(Duration(n, "s" | "")) => Right(n.toLong.seconds)
      case Some(other)                 =>
        Left(
          s"$name is \"$other\"; it must be a whole number of seconds, minutes or hours, such as " +
            "30s, 2m or 1h"
        )
