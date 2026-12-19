package ankka.gcp.plan

import ankka.gcp.contract.Status
import ankka.gcp.names.Roles

import java.time.Instant

/** One thing to do, as data. `Executor` does it through a port; nothing here reaches anything. */
enum Action:
  /** Say that a thing was seen absent and is being made, before it is. */
  case Acknowledge(status: Status)

  case MakeIdentity(id: String, description: String)

  /** Let one workload act as the account, and no other of this account's clusters. */
  case BindServiceAccount(email: String, member: String)

  case MakeBucket(name: String, settings: BucketSettings)
  case ChangeBucket(name: String, settings: BucketSettings)
  case GrantOnBucket(bucket: String, role: String, member: String)
  case RevokeOnBucket(bucket: String, role: String, member: String)
  case GrantOnKey(key: String, role: String, member: String)

  /**
   * Make a storage credential and put it in the Secret.
   *
   * @param held
   *   how many the identity had, ended ones counted: what tells the limit from another refusal
   */
  case IssueCredential(identity: String, secretName: String, how: Issue, held: Int)
  case EndCredentials(ids: Vector[String])

  case MakeRole(role: Roles.Custom)
  case SetSecretBindings(member: String, own: Vector[String], read: Vector[String])
  case SyncSecret(secretName: String, entries: Vector[(String, String)])

enum Issue:
  /**
   * Offer the Secret once. Taken, every credential in `endOnCreated` is in no Secret and is ended;
   * refused, only the one just made is, since one of the others may be in the Secret.
   */
  case Offer(endOnCreated: Vector[String])

  /** Write it over what the Secret holds. */
  case Replace

/** What to do about a request, and what to say once it is done. */
final case class Decision(actions: Vector[Action], report: Report)

enum Report:
  /** The status already says it. */
  case Nothing
  case Say(status: Status)

  /**
   * What is said depends on whether the Secret took the credential: `placed`, given when Google
   * Cloud made the one now in it, or `alreadyThere`.
   */
  case OnIssue(placed: Instant => Status, alreadyThere: Status)
