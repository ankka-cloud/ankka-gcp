package ankka.gcp.plan

import ankka.gcp.contract.{Kind, Spec}

/** A request's parameters, read once into what its kind means by them. */
enum Ask:
  case Identity(serviceAccount: String)
  case SecretAccess(identity: String, own: Vector[String], read: Vector[String])
  case SecretSync(secretName: String, entries: Vector[(String, String)], entryGeneration: Long)
  case Bucket(
      purpose: Purpose,
      location: Option[String],
      versioning: Boolean,
      softDeleteDays: Int,
      corsOrigins: Vector[String],
      kmsKey: Option[String],
      namePrefix: String,
      noncurrentVersionDays: Option[Int],
      name: Option[String],
      public: Boolean
  )
  case BucketCredential(buckets: Vector[String], identity: String, secretName: String)
  case WrappingKey(identity: String, key: String)

enum Purpose(val text: String):
  case Service extends Purpose("service")
  case Backup  extends Purpose("backup")

object Ask:

  /**
   * What a request asks, or which parameter is missing or is not what it must be. Whatever ends up
   * in a name, an address or a policy's condition is held to its alphabet here, so nothing a
   * request writes can be read there as anything else.
   */
  def of(spec: Spec): Either[String, Ask] =
    val p = Parameters(spec.parameters)
    spec.kind match
      case Kind.Identity =>
        p.matching("serviceAccount", DnsName, "a ServiceAccount's name").map(Identity(_))

      case Kind.SecretAccess =>
        for
          identity <- p.required("identity")
          own      <- p.listOf("own", SecretId, "a list of prefixes of secrets' ids")
          read     <- p.listOf("read", SecretId, "a list of prefixes of secrets' ids")
        yield SecretAccess(identity, own, read)

      case Kind.SecretSync =>
        for
          secretName <- p.matching("secretName", DnsName, "a Secret's name")
          entries    <- p.listOf("entries", Entry, "a list of NAME=id")
          generation <- p.number("entryGeneration")
        yield SecretSync(
          secretName,
          entries.map { case Entry(name, id) => name -> id }: @unchecked,
          generation
        )

      case Kind.Bucket =>
        for
          purposeText <- p.required("purpose")
          purpose     <- Purpose.values
            .find(_.text == purposeText)
            .toRight("purpose is not service or backup")
          versioning <- p.boolean("versioning")
          softDelete <- p.matching("softDeleteDays", Days, "a number of days")
          key        <- p.optional("kmsKey", KmsKey, "a Cloud KMS key's full name")
          prefix     <- p.optional("namePrefix", BucketPart, "a bucket name's prefix")
          noncurrent <- p.optional("noncurrentVersionDays", Days, "a number of days")
          name       <- p.optional("name", BucketPart, "a bucket's name")
          public     <- p.boolean("public")
          _          <- Either.cond(
            !(public && purpose == Purpose.Backup),
            (),
            "public is not for a backup bucket"
          )
          _ <- Either.cond(
            !(name.isDefined && purpose == Purpose.Backup),
            (),
            "name is not for a backup bucket"
          )
        yield Bucket(
          purpose,
          p.text("location"),
          versioning,
          softDelete.toInt,
          p.list("corsOrigins"),
          key,
          prefix.getOrElse(""),
          noncurrent.map(_.toInt),
          name,
          public
        )

      case Kind.BucketCredential =>
        for
          buckets <- (p.text("bucket"), p.text("buckets")) match
            case (Some(_), Some(_)) => Left("bucket and buckets are both given; one must be")
            case (Some(_), None)    => p.listOf("bucket", BucketPart, "a bucket's name")
            case (None, Some(_))    => p.listOf("buckets", BucketPart, "a list of buckets' names")
            case (None, None)       => Left("bucket is missing")
          identity   <- p.required("identity")
          secretName <- p.matching("secretName", DnsName, "a Secret's name")
        yield BucketCredential(buckets.distinct, identity, secretName)

      case Kind.WrappingKey =>
        for
          identity <- p.required("identity")
          key      <- p.matching("key", KmsKey, "a Cloud KMS key's full name")
        yield WrappingKey(identity, key)

      case Kind.Unknown(name) => Left(s"kind $name is not known")

  private val DnsName    = "[a-z0-9]([-a-z0-9.]{0,251}[a-z0-9])?".r
  private val BucketPart = "[a-z0-9]([-_.a-z0-9]{0,220}[a-z0-9])?".r
  private val SecretId   = "[A-Za-z0-9_-]{1,255}".r
  private val Entry      = "([-._A-Za-z0-9]{1,253})=([A-Za-z0-9_-]{1,255})".r
  private val Days       = "[0-9]{1,5}".r
  private val KmsKey     =
    "projects/[-a-z0-9.:]+/locations/[-a-z0-9]+/keyRings/[-_A-Za-z0-9]+/cryptoKeys/[-_A-Za-z0-9]+".r

  /** An absent parameter and an empty one are the same: ankka writes an empty one for none. */
  private final class Parameters(all: Map[String, String]):
    def text(key: String): Option[String] = all.get(key).map(_.trim).filter(_.nonEmpty)

    def list(key: String): Vector[String] =
      text(key).toVector.flatMap(_.split(',')).map(_.trim).filter(_.nonEmpty)

    def required(key: String): Either[String, String] = text(key).toRight(s"$key is missing")

    def matching(
        key: String,
        form: scala.util.matching.Regex,
        what: String
    ): Either[String, String] =
      required(key).flatMap(v => Either.cond(form.matches(v), v, s"$key is not $what"))

    def optional(
        key: String,
        form: scala.util.matching.Regex,
        what: String
    ): Either[String, Option[String]] =
      text(key).fold(Right(None))(v => Either.cond(form.matches(v), Some(v), s"$key is not $what"))

    def listOf(
        key: String,
        form: scala.util.matching.Regex,
        what: String
    ): Either[String, Vector[String]] =
      val values = list(key)
      Either.cond(values.forall(form.matches), values, s"$key is not $what")

    def boolean(key: String): Either[String, Boolean] = text(key) match
      case None | Some("false") => Right(false)
      case Some("true")         => Right(true)
      case Some(_)              => Left(s"$key is not true or false")

    def number(key: String): Either[String, Long] =
      required(key).flatMap(v =>
        Either.cond(v.length <= 18 && v.forall(_.isDigit), v.toLong, s"$key is not a number")
      )
