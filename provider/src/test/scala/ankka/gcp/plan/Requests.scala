package ankka.gcp.plan

import ankka.gcp.Settings
import ankka.gcp.contract.*
import ankka.gcp.names.{BucketNames, IdentityNames}

import java.time.Instant
import scala.concurrent.duration.*

/** Requests as ankka's operator writes them, for the suites of the plans. */
object Requests:

  val settings: Settings =
    Settings("gcp", "acme-test", "europe-west2", None, 1.hour, 5.minutes, "ankka-gcp 0.1.0")
  val now: Instant      = Instant.parse("2026-12-19T10:00:00Z")
  val namespace: String = "ankka-shop"
  val reports: Subject  = Subject("shop", "reports")
  val database: Subject = Subject("shop")
  val key: String       = "projects/acme-test/locations/europe-west2/keyRings/r/cryptoKeys/k"

  def emailOf(subject: Subject): String  = IdentityNames.emailOf(subject, settings.account)
  def memberOf(subject: Subject): String = IdentityNames.member(emailOf(subject))

  val bucketName: String = BucketNames.service("acme", "shop", "reports")
  val backupName: String = BucketNames.backup("acme", "shop")

  def request(
      kind: Kind,
      subject: Subject = reports,
      status: Option[Status] = None,
      generation: Long = 1,
      credential: Long = 0
  )(parameters: (String, String)*): CloudRequest =
    CloudRequest(
      namespace,
      s"${if subject.service.isEmpty then subject.project else subject.service}-${kind.text}",
      generation,
      "1",
      now,
      Spec("gcp", kind, subject, credential, parameters.toMap),
      status
    )

  def bucketRequest(
      changes: Map[String, String] = Map.empty,
      status: Option[Status] = None,
      subject: Subject = reports,
      generation: Long = 1
  ): CloudRequest =
    val plain = Map(
      "purpose"               -> "service",
      "location"              -> "europe-west2",
      "versioning"            -> "false",
      "softDeleteDays"        -> "0",
      "corsOrigins"           -> "",
      "kmsKey"                -> "",
      "namePrefix"            -> "acme",
      "noncurrentVersionDays" -> ""
    )
    request(Kind.Bucket, subject, status, generation)((plain ++ changes).toSeq*)

  def credentialRequest(
      status: Option[Status] = None,
      credential: Long = 1,
      generation: Long = 1,
      subject: Subject = reports,
      buckets: (String, String) = "bucket" -> bucketName,
      identity: Option[String] = None
  ): CloudRequest =
    request(Kind.BucketCredential, subject, status, generation, credential)(
      buckets,
      "identity"   -> identity.getOrElse(emailOf(subject)),
      "secretName" -> "reports-cloud-storage"
    )

  def said(decision: Decision): Status = decision.report match
    case Report.Say(status) => status
    case other              => munit.Assertions.fail(s"says $other")
