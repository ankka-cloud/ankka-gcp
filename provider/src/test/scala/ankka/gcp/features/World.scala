package ankka.gcp.features

import ankka.gcp.Settings
import ankka.gcp.contract.*
import ankka.gcp.plan.{BucketSettings, StorageKey}

import java.time.Duration

/** Who does something in the cloud account. */
enum Caller:
  case Identity(email: String)

  /** Whoever holds a storage credential, signing as an S3 client does. */
  case Signed(accessKey: String, secretKey: String)

  /** A reader with no credential at all. */
  case Anyone

enum ObjectAct:
  case Write, Read, ListAll

enum SecretAct:
  case Make, Add, Read, ListValues, Destroy, Delete

/**
 * Where the scenarios of `features/fulfilment/` happen: in memory, or in a cluster and a Google
 * Cloud project (`CloudWorld`). The steps say what is asked and what must be true; a world says how
 * each is done and found out there, and never from what the provider said of itself.
 */
trait World:

  /** The installation's settings, as the provider was started with them. */
  def settings: Settings

  def begin(): Unit
  def end(): Unit

  /** A project and a service of the feature's, as they are called here. */
  def subject(project: String, service: String): Subject
  def namespace(of: Subject): String
  def secretName(logical: String): String

  // ── the operator's side of the cluster ────────────────────────────────────

  def write(ref: Ref, spec: Spec): Unit
  def delete(ref: Ref): Unit
  def request(ref: Ref): Option[CloudRequest]

  /** Let the provider do all it will about a request as it now is. */
  def settle(ref: Ref): Unit

  def secret(namespace: String, name: String): Option[Map[String, String]]
  def putSecret(namespace: String, name: String, entries: Map[String, String]): Unit

  // ── the provider's process ────────────────────────────────────────────────

  def restart(): Unit
  def logged: String

  // ── time ──────────────────────────────────────────────────────────────────

  /** Almost all of the rotation grace since `ref`'s fulfilment reported a credential in place. */
  def almostGrace(ref: Ref): Unit

  /** The rotation grace, and what the provider allows beyond it. */
  def grace(ref: Ref): Unit

  /** Something that is so, or will be within a time Google Cloud takes to show it everywhere. */
  def eventually(what: String, within: Duration)(check: => Boolean): Unit

  // ── the cloud account, read and acted in ──────────────────────────────────

  def bucket(name: String): Option[BucketSettings]
  def admitsBrowser(bucket: String, origin: String): Boolean
  def encryptedWith(bucket: String): Option[String]
  def identityThere(email: String): Boolean
  def storageKeys(email: String): Vector[StorageKey]

  /** A storage credential made by an administrator, not the provider, and ended at once. */
  def spendStorageKey(email: String): Unit

  def putObject(bucket: String, name: String): Unit
  def objects(bucket: String): Set[String]

  def objectAct(by: Caller, act: ObjectAct, bucket: String): Boolean
  def readsPublicUrl(url: String, bucket: String): Boolean
  def opensOneObject(bucket: String): Boolean
  def makesBucket(email: String): Boolean
  def changesGrant(email: String, bucket: String): Boolean

  def putSecretValue(id: String, value: String): Unit
  def dropSecretValue(id: String): Unit
  def secretAct(email: String, act: SecretAct, id: String): Boolean
  def listsSecrets(email: String): Boolean

  def wrappingKey: String
  def wraps(email: String): Boolean
  def changesKey(email: String): Boolean
  def grantedOnKey: Set[String]

  def actsAs(namespace: String, serviceAccount: String, email: String): Boolean

  /**
   * What only the stand-ins can be made to do; anywhere else the scenario is ignored, saying why.
   */
  def offline(why: String): OfflineWorld

object World:
  /** How long Google Cloud may take to let a new storage credential work. */
  val NewCredential: Duration = Duration.ofSeconds(90)

  /** And to refuse an ended one: with the provider's minute, the five of SC-003. */
  val EndedCredential: Duration = Duration.ofMinutes(4)

  /** And to act on a changed policy. */
  val ChangedPolicy: Duration = Duration.ofMinutes(7)
