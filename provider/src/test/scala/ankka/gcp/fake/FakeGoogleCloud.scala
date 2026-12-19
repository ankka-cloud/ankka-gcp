package ankka.gcp.fake

import ankka.gcp.google.GoogleCloud.{BucketRead, NewStorageKey}
import ankka.gcp.google.{Call, GoogleCloud, GoogleError, SecretBytes}
import ankka.gcp.names.{IdentityNames, Roles}
import ankka.gcp.plan.{Binding, BucketSettings, Policy, ServiceAccount, StorageKey}

import java.time.Instant
import scala.collection.mutable

/**
 * One Google Cloud project in memory, which refuses what the real one does wherever a rule of the
 * provider rests on it: a name another customer holds, a place there is not, an eleventh storage
 * credential, a policy set under an old etag, a member that does not exist, and, for whoever acts
 * in it, anything no role grants them. `FakeGoogleCloudSuite` holds it to that.
 */
final class FakeGoogleCloud(val account: String, clock: Clock) extends GoogleCloud:
  import FakeGoogleCloud.*

  val number: Long = 420042L

  // ── what it holds ─────────────────────────────────────────────────────────

  final class Bucket(val owner: Long, var settings: BucketSettings):
    var policy: Policy                       = Policy("e0", Vector.empty)
    val objects: mutable.Map[String, String] = mutable.Map.empty
    val madeAt: Instant                      = clock.now()

  final class Account(val id: String, val description: String):
    val email: String  = IdentityNames.email(id, account)
    var policy: Policy = Policy("e0", Vector.empty)

  final class Key(val id: String, val identity: String, val secret: String, val madeAt: Instant):
    var active: Boolean = true

  final class Secret:
    /** Newest last; none is a version that is disabled or destroyed. */
    var versions: Vector[Option[String]] = Vector.empty

  val buckets: mutable.Map[String, Bucket]       = mutable.Map.empty
  val accounts: mutable.Map[String, Account]     = mutable.Map.empty
  val keys: mutable.ArrayBuffer[Key]             = mutable.ArrayBuffer.empty
  val secrets: mutable.Map[String, Secret]       = mutable.Map.empty
  val roles: mutable.Map[String, Vector[String]] = mutable.Map.empty
  val wrappingKeys: mutable.Map[String, Policy]  = mutable.Map.empty
  var policy: Policy                             = Policy("e0", Vector.empty)
  private var etags                              = 0

  // ── what a suite asks of it ───────────────────────────────────────────────

  /** Every call, in order, and what it was about. */
  val calls: mutable.ArrayBuffer[(Call, String)] = mutable.ArrayBuffer.empty

  /** What every call answers with, while there is trouble. */
  var trouble: Option[GoogleError] = None

  /** Permissions the provider's identity has not been granted. */
  var lacking: Set[String] = Set.empty

  /** After a call has done what it does, before its answer is seen: where a provider may stop. */
  var after: Call => Unit = _ => ()

  /** An account is not seen by a read for this many reads after it is made. */
  var readsBehind: Int = 0

  def keysOf(identity: String): Vector[Key] = keys.filter(_.identity == identity).toVector

  def made: Boolean = buckets.nonEmpty || accounts.nonEmpty || keys.nonEmpty || roles.nonEmpty

  // ── the port ──────────────────────────────────────────────────────────────

  private def answer[A](call: Call, about: String)(body: => Answer[A]): Answer[A] = synchronized {
    calls += call -> about
    trouble.map(Left(_)).getOrElse {
      call.permissions.find(lacking) match
        case Some(p) =>
          Left(GoogleError.Refused(s"ankka-gcp@$account does not have $p access to $about."))
        case None =>
          val result = body
          if result.isRight then after(call)
          result
    }
  }

  private def etag(): String =
    etags += 1
    s"e$etags"

  /** A policy set where one was read: the same etag, and no member that does not exist. */
  private def settable(now: Policy, wanted: Policy): Answer[Policy] =
    val unknown = wanted.bindings
      .flatMap(_.members)
      .filter(m => m.startsWith("serviceAccount:ak-"))
      .map(_.stripPrefix("serviceAccount:"))
      .find(email => !accounts.contains(email))
    if wanted.etag != now.etag then Left(GoogleError.AlreadyExists("a policy another changed"))
    else if unknown.isDefined then Left(GoogleError.NotYet(s"the service account ${unknown.get}"))
    else if wanted.bindings.exists(_.condition.exists(_.expression.split("\\|\\|").length > 13))
    then Left(GoogleError.Refused("The condition has more than 12 logical operators."))
    else Right(wanted.copy(etag = etag()))

  def projectNumber(): Answer[Long]   = answer(Call.GetProject, account)(Right(number))
  def projectPolicy(): Answer[Policy] = answer(Call.GetProjectPolicy, account)(Right(policy))
  def setProjectPolicy(wanted: Policy): Answer[Unit] = answer(Call.SetProjectPolicy, account) {
    val missing = wanted.bindings
      .map(_.role)
      .filter(_.startsWith("projects/"))
      .find(r => !roles.contains(r))
    missing match
      case Some(role) => Left(GoogleError.Refused(s"Role $role does not exist."))
      case None       => settable(policy, wanted).map(policy = _)
  }

  def serviceAccount(email: String): Answer[Option[ServiceAccount]] =
    answer(Call.GetServiceAccount, email) {
      if accounts.contains(email) && readsBehind > 0 then
        readsBehind -= 1
        Right(None)
      else Right(accounts.get(email).map(a => ServiceAccount(a.email, a.description)))
    }

  def createServiceAccount(id: String, description: String): Answer[Unit] =
    answer(Call.CreateServiceAccount, id) {
      val made = Account(id, description)
      if accounts.contains(made.email) then Left(GoogleError.AlreadyExists(made.email))
      else Right(accounts(made.email) = made)
    }

  def serviceAccountPolicy(email: String): Answer[Policy] =
    answer(Call.GetServiceAccountPolicy, email) {
      accounts.get(email).map(_.policy).toRight(GoogleError.NotYet(email))
    }

  def setServiceAccountPolicy(email: String, wanted: Policy): Answer[Unit] =
    answer(Call.SetServiceAccountPolicy, email) {
      accounts
        .get(email)
        .toRight(GoogleError.NotYet(email))
        .flatMap(a => settable(a.policy, wanted).map(a.policy = _))
    }

  def hasRole(role: Roles.Custom): Answer[Boolean] =
    answer(Call.GetRole, role.id)(Right(roles.contains(role.name(account))))

  def createRole(role: Roles.Custom): Answer[Unit] =
    answer(Call.CreateRole, role.id)(Right(roles(role.name(account)) = role.permissions))

  def bucket(name: String): Answer[BucketRead] =
    answer(Call.GetBucket, name)(Right(buckets.get(name) match
      case None                         => BucketRead.Absent
      case Some(b) if b.owner != number =>
        BucketRead.Forbidden(s"ankka-gcp does not have storage.buckets.get access to $name.")
      case Some(b) => BucketRead.Held(b.owner, b.settings)))

  private def refused(settings: BucketSettings): Option[GoogleError] =
    if !Places(settings.location) then
      Some(GoogleError.Refused("The specified location constraint is not valid."))
    else if settings.softDeleteSeconds != 0 && settings.softDeleteSeconds < 3 * 86400 then
      Some(
        GoogleError.Refused("Soft delete policy retention duration must be 0 or at least 3 days.")
      )
    else
      settings.kmsKey.flatMap { key =>
        val agent = IdentityNames.member(agentEmail)
        Option.when(!wrappingKeys.get(key).exists(_.grants(Roles.EncrypterDecrypter, agent)))(
          GoogleError.Refused(s"Permission denied on Cloud KMS key $key for $agentEmail.")
        )
      }

  def createBucket(name: String, settings: BucketSettings): Answer[Unit] =
    answer(Call.CreateBucket, name) {
      if buckets.contains(name) then Left(GoogleError.AlreadyExists(name))
      else refused(settings).toLeft(buckets(name) = Bucket(number, settings))
    }

  def changeBucket(name: String, settings: BucketSettings): Answer[Unit] =
    answer(Call.ChangeBucket, name) {
      ours(name).flatMap(b =>
        refused(settings).toLeft(b.settings = settings.copy(location = b.settings.location))
      )
    }

  private def ours(name: String): Answer[Bucket] =
    buckets.get(name).filter(_.owner == number).toRight(GoogleError.NotFound(s"no bucket $name"))

  def bucketPolicy(name: String): Answer[Policy] =
    answer(Call.GetBucketPolicy, name)(ours(name).map(_.policy))

  def setBucketPolicy(name: String, wanted: Policy): Answer[Unit] =
    answer(Call.SetBucketPolicy, name) {
      ours(name).flatMap { b =>
        if !b.settings.public && wanted.bindings.exists(_.members.contains(Roles.Anyone)) then
          Left(
            GoogleError.Refused("allUsers is not allowed: public access prevention is enforced.")
          )
        else settable(b.policy, wanted).map(b.policy = _)
      }
    }

  val agentEmail: String = s"service-$number@gs-project-accounts.iam.gserviceaccount.com"

  def storageAgent(): Answer[String] = answer(Call.GetStorageAgent, account)(Right(agentEmail))

  def storageKeys(identity: String): Answer[Vector[StorageKey]] =
    answer(Call.ListStorageKeys, identity)(
      Right(keysOf(identity).map(k => StorageKey(k.id, k.madeAt, k.active)))
    )

  def createStorageKey(identity: String): Answer[NewStorageKey] =
    answer(Call.CreateStorageKey, identity) {
      if !accounts.contains(identity) then Left(GoogleError.NotYet(s"the identity $identity"))
      else if keysOf(identity).size >= 10 then
        Left(GoogleError.TooManyCredentials("HMAC key limit reached for the service account."))
      else
        val key = issue(identity)
        Right(NewStorageKey(StorageKey(key.id, key.madeAt, key.active), SecretBytes.of(key.secret)))
    }

  /** A storage credential made by someone else than the provider, or by the provider's own call. */
  def issue(identity: String): Key =
    // No two are made at one moment, as no two are to Google Cloud.
    clock.pass(java.time.Duration.ofMillis(1))
    val key = Key(s"GOOG1E${keys.size + 1}", identity, s"hmac-secret-${keys.size + 1}", clock.now())
    keys += key
    key

  def deactivateStorageKey(id: String): Answer[Unit] =
    answer(Call.DeactivateStorageKey, id) {
      keys.find(_.id == id).toRight(GoogleError.NotFound(id)).map(_.active = false)
    }

  def secretValue(id: String): Answer[Option[SecretBytes]] =
    answer(Call.ReadSecret, id)(
      Right(secrets.get(id).flatMap(_.versions.lastOption).flatten.map(SecretBytes.of))
    )

  def keyPolicy(key: String): Answer[Policy] =
    answer(Call.GetKeyPolicy, key)(wrappingKeys.get(key).toRight(noKey(key)))

  def setKeyPolicy(key: String, wanted: Policy): Answer[Unit] =
    answer(Call.SetKeyPolicy, key)(
      wrappingKeys
        .get(key)
        .toRight(noKey(key))
        .flatMap(settable(_, wanted))
        .map(wrappingKeys(key) = _)
    )

  private def noKey(key: String) = GoogleError.NotFound(s"CryptoKey $key not found.")

  // ── whoever acts in it ────────────────────────────────────────────────────

  private def holds(
      policies: Seq[Policy],
      member: String,
      permission: String,
      name: String
  ): Boolean =
    policies.flatMap(_.bindings).exists { (b: Binding) =>
      (b.members.contains(member) || b.members.contains(Roles.Anyone)) &&
      roles.getOrElse(b.role, Contents.getOrElse(b.role, Vector.empty)).contains(permission) &&
      b.condition.forall(c => admits(c.expression, name))
    }

  /** The one form of condition there is here: a name that starts with one of several texts. */
  private def admits(expression: String, name: String): Boolean =
    StartsWith.findAllMatchIn(expression).map(_.group(1)).exists(name.startsWith)

  /** Whether a member may do a thing to the project itself. */
  def may(member: String, permission: String): Boolean =
    holds(Seq(policy), member, permission, s"projects/$number")

  def mayWithSecret(member: String, permission: String, id: String): Boolean =
    holds(Seq(policy), member, permission, s"projects/$number/secrets/$id")

  def mayWithBucket(member: String, permission: String, name: String): Boolean =
    buckets
      .get(name)
      .exists(b =>
        holds(Seq(policy, b.policy), member, permission, s"projects/_/buckets/$name") &&
          // Enforced prevention refuses anyone, whatever a policy says.
          (member != Roles.Anyone || b.settings.public)
      )

  def mayWithKey(member: String, permission: String, key: String): Boolean =
    wrappingKeys.get(key).exists(p => holds(Seq(policy, p), member, permission, key))

  def mayActAs(member: String, email: String): Boolean =
    accounts
      .get(email)
      .exists(a => holds(Seq(a.policy), member, "iam.serviceAccounts.getAccessToken", email))

  /** Who signs with a storage credential, when it works and its secret is right. */
  def signer(id: String, secret: String): Option[String] =
    keys
      .find(k => k.id == id && k.secret == secret && k.active)
      .map(k => IdentityNames.member(k.identity))

object FakeGoogleCloud:

  private val StartsWith = """resource\.name\.startsWith\("([^"]*)"\)""".r

  private val Places =
    Set("EUROPE-WEST2", "EUROPE-WEST6", "EUROPE-WEST1", "US-EAST1", "US-CENTRAL1", "EU", "US")

  /** What each role the provider grants holds, from Google's role reference, 2026-12-19. */
  val Contents: Map[String, Vector[String]] = Map(
    Roles.ObjectUser -> Vector("create", "get", "list", "delete", "update").map(v =>
      s"storage.objects.$v"
    ),
    Roles.ObjectViewer         -> Vector("storage.objects.get", "storage.objects.list"),
    Roles.SecretAccessor       -> Vector("secretmanager.versions.access"),
    Roles.WorkloadIdentityUser -> Vector("iam.serviceAccounts.getAccessToken"),
    Roles.EncrypterDecrypter   -> Vector(
      "cloudkms.cryptoKeyVersions.useToEncrypt",
      "cloudkms.cryptoKeyVersions.useToDecrypt"
    )
  )
