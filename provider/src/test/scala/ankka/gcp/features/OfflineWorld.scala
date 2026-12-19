package ankka.gcp.features

import ankka.gcp.contract.*
import ankka.gcp.exec.Executor
import ankka.gcp.fake.*
import ankka.gcp.names.{IdentityNames, Roles}
import ankka.gcp.plan.{Answering, BucketSettings, StorageKey}
import ankka.gcp.{Provider, Settings}
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

import java.time.Duration
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/**
 * The real plans, executor and loop over a cluster and a Google Cloud in memory, with a clock the
 * suite moves.
 */
final class OfflineWorld extends World:

  private val plain = Settings(
    provider = "gcp",
    account = "acme-test",
    location = "europe-west2",
    kmsKey = None,
    rotationGrace = 1.hour,
    retryInterval = 5.minutes,
    version = "ankka-gcp 0.0.0-test"
  )

  private var now: Settings              = plain
  private var provider: Option[Provider] = None
  var clock: Clock                       = Clock()
  var google: FakeGoogleCloud            = FakeGoogleCloud(plain.account, clock)
  var cluster: FakeCluster               = FakeCluster(clock)

  private val lines = ListAppender[ILoggingEvent]()
  private val log   = LoggerFactory.getLogger("ankka.gcp").asInstanceOf[Logger]

  def settings: Settings = now

  def begin(): Unit =
    clock = Clock()
    google = FakeGoogleCloud(plain.account, clock)
    google.wrappingKeys(wrappingKey) = ankka.gcp.plan.Policy("e0", Vector.empty)
    cluster = FakeCluster(clock)
    now = plain
    lines.list.clear()
    lines.start()
    log.addAppender(lines)
    start()

  def end(): Unit =
    stop()
    log.detachAppender(lines): Unit

  def subject(project: String, service: String): Subject = Subject(project, service)
  def namespace(of: Subject): String                     = s"ankka-${of.project}"
  def secretName(logical: String): String                = logical

  // ── the process ───────────────────────────────────────────────────────────

  def start(): Unit =
    val executor = Executor(now, google, cluster, () => clock.now())
    val started  = Provider(cluster, executor, () => clock.now())
    started.observe()
    provider = Some(started)
    run()

  def stop(): Unit =
    provider.foreach(_.stop())
    provider = None

  def restart(): Unit =
    stop()
    start()

  def restartWith(settings: Settings): Unit =
    stop()
    now = settings
    start()

  def running: Boolean = provider.isDefined

  /** Everything due, unless the provider stops on the way. */
  def run(): Unit =
    try provider.foreach(_.runDue())
    catch
      case _: Stopped =>
        google.after = _ => ()
        cluster.afterWrite = () => ()
        stop()

  def pass(by: Duration): Unit =
    clock.pass(by)
    run()

  def logged: String =
    lines.list.asScala
      .map(e => s"${e.getFormattedMessage} ${Option(e.getThrowableProxy).fold("")(_.getMessage)}")
      .mkString("\n")

  // ── the cluster ───────────────────────────────────────────────────────────

  def write(ref: Ref, spec: Spec): Unit =
    cluster.write(ref, spec)
    run()
  def delete(ref: Ref): Unit =
    cluster.delete(ref)
    run()
  def request(ref: Ref): Option[CloudRequest] = cluster.request(ref)
  def settle(ref: Ref): Unit                  = run()

  def secret(namespace: String, name: String): Option[Map[String, String]] =
    cluster.secrets.get(namespace -> name)
  def putSecret(namespace: String, name: String, entries: Map[String, String]): Unit =
    cluster.secrets(namespace -> name) = entries

  // ── time ──────────────────────────────────────────────────────────────────

  private def graceEnd(ref: Ref) =
    cluster.request(ref).flatMap(_.status).flatMap(Answering.graceEnd(_, now)).get

  private def until(moment: java.time.Instant): Unit =
    val left = Duration.between(clock.now(), moment)
    if !left.isNegative then pass(left)

  def almostGrace(ref: Ref): Unit =
    val reported = cluster.request(ref).flatMap(_.status).flatMap(_.credentialReportedAt).get
    until(reported.plusMillis(now.rotationGrace.toMillis).minusSeconds(60))

  def grace(ref: Ref): Unit =
    val end    = graceEnd(ref)
    val before = google.keys.count(_.active)
    until(end.minusSeconds(1))
    assert(google.keys.count(_.active) == before, "a storage credential ended inside the grace")
    until(end)

  def eventually(what: String, within: Duration)(check: => Boolean): Unit = assert(check, what)

  // ── the cloud account ─────────────────────────────────────────────────────

  def bucket(name: String): Option[BucketSettings] = google.buckets.get(name).map(_.settings)
  def admitsBrowser(bucket: String, origin: String): Boolean =
    google.buckets(bucket).settings.corsOrigins.contains(origin)
  def encryptedWith(bucket: String): Option[String]  = google.buckets(bucket).settings.kmsKey
  def identityThere(email: String): Boolean          = google.accounts.contains(email)
  def storageKeys(email: String): Vector[StorageKey] =
    google.keysOf(email).map(k => StorageKey(k.id, k.madeAt, k.active))
  def spendStorageKey(email: String): Unit = google.issue(email).active = false

  def putObject(bucket: String, name: String): Unit =
    google.buckets(bucket).objects(name) = "kept"
  def objects(bucket: String): Set[String] = google.buckets(bucket).objects.keySet.toSet

  private def member(caller: Caller): Option[String] = caller match
    case Caller.Identity(email)    => Some(IdentityNames.member(email))
    case Caller.Signed(id, secret) => google.signer(id, secret)
    case Caller.Anyone             => Some(Roles.Anyone)

  def objectAct(by: Caller, act: ObjectAct, bucket: String): Boolean =
    val permission = act match
      case ObjectAct.Write   => "storage.objects.create"
      case ObjectAct.Read    => "storage.objects.get"
      case ObjectAct.ListAll => "storage.objects.list"
    member(by).exists(google.mayWithBucket(_, permission, bucket))

  def readsPublicUrl(url: String, bucket: String): Boolean =
    url == s"https://storage.googleapis.com/$bucket" &&
      objectAct(Caller.Anyone, ObjectAct.Read, bucket)

  /** Uniform access admits no grant on one object, and enforced prevention none to anyone. */
  def opensOneObject(bucket: String): Boolean =
    val held = google.buckets(bucket).settings
    !held.uniformAccess || held.public
  def makesBucket(email: String): Boolean =
    google.may(IdentityNames.member(email), "storage.buckets.create")
  def changesGrant(email: String, bucket: String): Boolean =
    google.mayWithBucket(IdentityNames.member(email), "storage.buckets.setIamPolicy", bucket)

  def putSecretValue(id: String, value: String): Unit =
    val cloud = google
    val held  = cloud.secrets.getOrElseUpdate(id, cloud.Secret())
    held.versions = held.versions :+ Some(value)
  def dropSecretValue(id: String): Unit =
    google.secrets(id).versions = google.secrets(id).versions.map(_ => None)

  def secretAct(email: String, act: SecretAct, id: String): Boolean =
    val me = IdentityNames.member(email)
    act match
      case SecretAct.Make       => google.may(me, "secretmanager.secrets.create")
      case SecretAct.Add        => google.mayWithSecret(me, "secretmanager.versions.add", id)
      case SecretAct.Read       => google.mayWithSecret(me, "secretmanager.versions.access", id)
      case SecretAct.ListValues => google.mayWithSecret(me, "secretmanager.versions.list", id)
      case SecretAct.Destroy    => google.mayWithSecret(me, "secretmanager.versions.destroy", id)
      case SecretAct.Delete     => google.mayWithSecret(me, "secretmanager.secrets.delete", id)
  def listsSecrets(email: String): Boolean =
    google.may(IdentityNames.member(email), "secretmanager.secrets.list")

  val wrappingKey: String =
    "projects/acme-test/locations/europe-west2/keyRings/installation/cryptoKeys/wrapping"

  def wraps(email: String): Boolean =
    val me = IdentityNames.member(email)
    google.mayWithKey(me, "cloudkms.cryptoKeyVersions.useToEncrypt", wrappingKey) &&
    google.mayWithKey(me, "cloudkms.cryptoKeyVersions.useToDecrypt", wrappingKey)
  def changesKey(email: String): Boolean =
    val me = IdentityNames.member(email)
    google.mayWithKey(me, "cloudkms.cryptoKeys.setIamPolicy", wrappingKey) ||
    google.mayWithKey(me, "cloudkms.cryptoKeys.getIamPolicy", wrappingKey)
  def grantedOnKey: Set[String] =
    google.wrappingKeys(wrappingKey).bindings.flatMap(_.members).toSet

  def actsAs(namespace: String, serviceAccount: String, email: String): Boolean =
    google.mayActAs(IdentityNames.workload(now.account, namespace, serviceAccount), email)

  def offline(why: String): OfflineWorld = this
