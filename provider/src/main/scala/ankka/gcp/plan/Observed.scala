package ankka.gcp.plan

import ankka.gcp.contract.Ref
import ankka.gcp.names.Roles

import java.time.Instant

/**
 * What Google Cloud and the cluster held at one moment, of what one request's kind needs to know.
 */
enum Observed:
  /**
   * @param bound
   *   whether the request's ServiceAccount may act as the account
   * @param ungranted
   *   the subject's buckets already made that the identity is not granted on
   */
  case Identity(account: Option[ServiceAccount], bound: Boolean, ungranted: Vector[String])

  /** @param keyAgent when the request names a key, who encrypts with it and whether it may */
  case Bucket(bucket: BucketSeen, identityThere: Boolean, keyAgent: Option[KeyAgent])

  /**
   * @param others
   *   the other bucket credential requests that name the same identity
   * @param secretThere
   *   asked only when no credential generation is in place
   */
  case Credential(
      identityThere: Boolean,
      buckets: Vector[(String, BucketSeen)],
      keys: Vector[StorageKey],
      others: Vector[Holder],
      secretThere: Boolean
  )

  case SecretAccess(
      identityThere: Boolean,
      missingRoles: Vector[Roles.Custom],
      projectNumber: Long,
      policy: Policy
  )

  /** Nothing ahead of the decision: a value is read by the action that writes it. */
  case SecretSync

  case WrappingKey(identityThere: Boolean, mayUse: Boolean)

final case class ServiceAccount(email: String, description: String)

/** A bucket as Google Cloud answers for its name. */
enum BucketSeen:
  case Absent
  case HeldOutside
  case Ours(settings: BucketSettings, policy: Policy)

/**
 * Everything the provider sets of a bucket, in Google Cloud's terms.
 *
 * @param location
 *   as Cloud Storage spells it
 */
final case class BucketSettings(
    location: String,
    versioning: Boolean,
    softDeleteSeconds: Long,
    corsOrigins: Vector[String],
    noncurrentVersionDays: Option[Int],
    kmsKey: Option[String],
    public: Boolean,
    labels: Map[String, String],
    /** Access by policy alone and never by an object's own list. Every bucket has it. */
    uniformAccess: Boolean = true
)

/** Cloud Storage's own identity for the project, which encrypts what a bucket with a key holds. */
final case class KeyAgent(email: String, mayUse: Boolean)

/** A storage credential as Google Cloud lists it: everything but its secret. */
final case class StorageKey(id: String, madeAt: Instant, active: Boolean)

/** Another bucket credential request for the same identity. */
final case class Holder(ref: Ref, createdAt: Instant, inPlace: Boolean)
