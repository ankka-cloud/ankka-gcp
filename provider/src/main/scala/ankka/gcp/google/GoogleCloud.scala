package ankka.gcp.google

import ankka.gcp.names.Roles
import ankka.gcp.plan.{BucketSettings, Policy, ServiceAccount, StorageKey}

/**
 * Everything the provider can ask of Google Cloud, in the installation's one project. There is no
 * call here that deletes, and none that makes a key file: what this does not have, no code of the
 * provider can do.
 */
trait GoogleCloud:
  import GoogleCloud.*

  type Answer[A] = Either[GoogleError, A]

  def projectNumber(): Answer[Long]
  def projectPolicy(): Answer[Policy]
  def setProjectPolicy(policy: Policy): Answer[Unit]

  def serviceAccount(email: String): Answer[Option[ServiceAccount]]
  def createServiceAccount(id: String, description: String): Answer[Unit]
  def serviceAccountPolicy(email: String): Answer[Policy]
  def setServiceAccountPolicy(email: String, policy: Policy): Answer[Unit]

  /** Whether the project has a role of its own by this id, and it is not deleted. */
  def hasRole(role: Roles.Custom): Answer[Boolean]
  def createRole(role: Roles.Custom): Answer[Unit]

  def bucket(name: String): Answer[BucketRead]
  def createBucket(name: String, settings: BucketSettings): Answer[Unit]
  def changeBucket(name: String, settings: BucketSettings): Answer[Unit]
  def bucketPolicy(name: String): Answer[Policy]
  def setBucketPolicy(name: String, policy: Policy): Answer[Unit]

  /** The email of Cloud Storage's own identity for the project. */
  def storageAgent(): Answer[String]

  def storageKeys(identity: String): Answer[Vector[StorageKey]]
  def createStorageKey(identity: String): Answer[NewStorageKey]
  def deactivateStorageKey(id: String): Answer[Unit]

  /**
   * A secret's latest value; none when there is no secret, no version, or the latest is not
   * enabled.
   */
  def secretValue(id: String): Answer[Option[SecretBytes]]

  def keyPolicy(key: String): Answer[Policy]
  def setKeyPolicy(key: String, policy: Policy): Answer[Unit]

object GoogleCloud:

  enum BucketRead:
    case Absent

    /** Google Cloud will not say more of it to this project's provider, and why. */
    case Forbidden(reason: String)
    case Held(projectNumber: Long, settings: BucketSettings)

  /** A storage credential and, this once, its secret. */
  final case class NewStorageKey(key: StorageKey, secret: SecretBytes)

/** A value that is never printed: not in a log line, an error or a status. */
final class SecretBytes(val bytes: Array[Byte]):
  override def toString: String = "(a secret value)"

object SecretBytes:
  def of(text: String): SecretBytes =
    SecretBytes(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
