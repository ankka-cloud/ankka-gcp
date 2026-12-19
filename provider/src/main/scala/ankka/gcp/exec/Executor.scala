package ankka.gcp.exec

import ankka.gcp.Settings
import ankka.gcp.cluster.Cluster
import ankka.gcp.contract.*
import ankka.gcp.google.GoogleCloud.BucketRead
import ankka.gcp.google.{GoogleCloud, GoogleError}
import ankka.gcp.names.{IdentityNames, Roles}
import ankka.gcp.plan.*
import ankka.gcp.plan.Answering.Judgement
import org.slf4j.LoggerFactory

import java.time.Instant

/**
 * One pass over one request: read it as it now is, look at what its kind needs to know, decide, do,
 * say. The only caller of Google Cloud and of the cluster. Every step finds or makes, so a pass
 * that stopped anywhere is mended by the next.
 */
final class Executor(
    settings: Settings,
    google: GoogleCloud,
    cluster: Cluster,
    clock: () => Instant
):
  import Executor.*

  private type Answer[A] = Either[GoogleError, A]

  private val log = LoggerFactory.getLogger(classOf[Executor])

  /** What a pass ended with, and when the request is to be looked at again. */
  def pass(ref: Ref): Next =
    cluster.request(ref) match
      case None          => Next.Rest
      case Some(request) =>
        Answering.judge(request, settings, clock()) match
          case Judgement.Leave(again)   => again.fold(Next.Rest)(Next.At(_))
          case Judgement.Answer(status) => say(request, status)
          case Judgement.Look(ask)      =>
            observe(request, ask).fold(
              error => say(request, sayOf(request, error)),
              observed => carryOut(request, Plan.decide(request, settings, observed, clock()))
            )

  // ── looking ───────────────────────────────────────────────────────────────

  private lazy val number = Remembered(() => google.projectNumber())

  private def observe(request: CloudRequest, ask: Ask): Answer[Observed] =
    val subject = request.spec.subject
    val own     = IdentityNames.emailOf(subject, settings.account)
    val member  = IdentityNames.member(own)

    ask match
      case Ask.Identity(serviceAccount) =>
        val workload = IdentityNames.workload(settings.account, request.namespace, serviceAccount)
        for
          account <- google.serviceAccount(own)
          bound   <- account match
            case None    => Right(false)
            case Some(_) =>
              google.serviceAccountPolicy(own).map(_.grants(Roles.WorkloadIdentityUser, workload))
          ungranted <- each(bucketsOf(request)) { bucket =>
            google.bucketPolicy(bucket) match
              // Removed by an administrator since: the bucket's own request says so.
              case Left(GoogleError.NotFound(_)) => Right(None)
              case read => read.map(p => Option.when(!p.grants(Roles.ObjectUser, member))(bucket))
          }
        yield Observed.Identity(account, bound, ungranted.flatten)

      case ask: Ask.Bucket =>
        for
          seen  <- bucket(BucketPlan.nameOf(subject, settings, ask))
          there <- identityThere(request, own)
          agent <- ask.kmsKey match
            case None      => Right(None)
            case Some(key) =>
              for
                email  <- google.storageAgent()
                policy <- google.keyPolicy(key)
              yield Some(
                KeyAgent(
                  email,
                  policy.grants(Roles.EncrypterDecrypter, IdentityNames.member(email))
                )
              )
        yield Observed.Bucket(seen, there, agent)

      case Ask.BucketCredential(buckets, identity, secretName) =>
        val inPlace = request.status.exists(_.credentialGeneration.isDefined)
        for
          there <- google.serviceAccount(identity).map(_.isDefined)
          seen  <- each(buckets)(name => bucket(name).map(name -> _))
          keys  <- if there then google.storageKeys(identity) else Right(Vector.empty)
        yield Observed.Credential(
          identityThere = there,
          buckets = seen,
          keys = keys,
          others = if inPlace then Vector.empty else others(request, identity),
          secretThere = !inPlace && cluster.secretThere(request.namespace, secretName)
        )

      case Ask.SecretAccess(identity, _, _) =>
        for
          there   <- google.serviceAccount(identity).map(_.isDefined)
          missing <- each(Vector(Roles.SecretCreator, Roles.SecretOwner))(role =>
            google.hasRole(role).map(has => Option.when(!has)(role))
          )
          project <- number()
          policy  <- google.projectPolicy()
        yield Observed.SecretAccess(there, missing.flatten, project, policy)

      case _: Ask.SecretSync => Right(Observed.SecretSync)

      case Ask.WrappingKey(identity, key) =>
        for
          there  <- google.serviceAccount(identity).map(_.isDefined)
          policy <- google.keyPolicy(key)
        yield Observed.WrappingKey(
          there,
          policy.grants(Roles.EncrypterDecrypter, IdentityNames.member(identity))
        )

  private def bucket(name: String): Answer[BucketSeen] =
    google.bucket(name).flatMap {
      case BucketRead.Absent            => Right(BucketSeen.Absent)
      case BucketRead.Forbidden         => Right(BucketSeen.HeldOutside)
      case BucketRead.Held(owner, held) =>
        number().flatMap { ours =>
          if owner != ours then Right(BucketSeen.HeldOutside)
          else google.bucketPolicy(name).map(BucketSeen.Ours(held, _))
        }
    }

  /** The requests of the same subject beside this one, read from the cluster. */
  private def beside(request: CloudRequest, kind: Kind): Vector[CloudRequest] =
    cluster
      .requests()
      .filter(r =>
        r.namespace == request.namespace && r.spec.provider == settings.provider &&
          r.spec.kind == kind && r.spec.subject == request.spec.subject
      )

  private def bucketsOf(request: CloudRequest): Vector[String] =
    beside(request, Kind.Bucket)
      .flatMap(_.status.flatMap(_.outputs.get(BucketPlan.Output)))
      .distinct

  /**
   * An account made a moment ago may not be read back yet; its request having been answered says as
   * much.
   */
  private def identityThere(request: CloudRequest, own: String): Answer[Boolean] =
    google.serviceAccount(own).map { account =>
      account.isDefined || beside(request, Kind.Identity).exists(
        _.status.exists(s => s.fulfilled && s.outputs.get(IdentityPlan.Output).contains(own))
      )
    }

  private def others(request: CloudRequest, identity: String): Vector[Holder] =
    cluster
      .requests()
      .filter(r =>
        r.ref != request.ref && r.spec.provider == settings.provider &&
          r.spec.kind == Kind.BucketCredential && r.spec.parameters
            .get("identity")
            .contains(identity)
      )
      .map(r => Holder(r.ref, r.createdAt, r.status.exists(_.credentialGeneration.isDefined)))

  // ── doing, and saying ─────────────────────────────────────────────────────

  private def carryOut(request: CloudRequest, decision: Decision): Next =
    @annotation.tailrec
    def go(now: CloudRequest, left: List[Action], issued: Option[Issued]): Next =
      left match
        case Action.Acknowledge(status) :: rest =>
          write(now, status)
          go(now.copy(status = Some(status)), rest, issued)
        case action :: rest =>
          perform(now, action) match
            // Seen absent, and yet there when it was to be made, in one pass: it was there before this
            // request, and Google Cloud had not shown it yet. That it was being made is taken back, so
            // that the next pass finds it as what it is.
            case Left(error: GoogleError.AlreadyExists) if makes(action) =>
              say(now.copy(status = request.status), sayOf(request, error))
            case Left(error)   => say(now, sayOf(now, error))
            case Right(result) => go(now, rest, result.orElse(issued))
        case Nil =>
          (decision.report, issued) match
            case (Report.Nothing, _)                                  => next(now.status)
            case (Report.Say(status), _)                              => say(now, status)
            case (Report.OnIssue(placed, _), Some(Issued.Placed(at))) => say(now, placed(at))
            case (Report.OnIssue(_, already), _)                      => say(now, already)
    go(request, decision.actions.toList, None)

  private def makes(action: Action): Boolean = action match
    case _: Action.MakeIdentity | _: Action.MakeBucket => true
    case _                                             => false

  private def perform(request: CloudRequest, action: Action): Answer[Option[Issued]] =
    action match
      case Action.Acknowledge(_) => Right(None)

      case Action.MakeIdentity(id, description) =>
        google.createServiceAccount(id, description).map(_ => None)
      case Action.BindServiceAccount(email, member) =>
        change(google.serviceAccountPolicy(email), google.setServiceAccountPolicy(email, _))(
          _.granting(Roles.WorkloadIdentityUser, member)
        )

      case Action.MakeBucket(name, wanted)   => google.createBucket(name, wanted).map(_ => None)
      case Action.ChangeBucket(name, wanted) => google.changeBucket(name, wanted).map(_ => None)
      case Action.GrantOnBucket(name, role, member) =>
        change(google.bucketPolicy(name), google.setBucketPolicy(name, _))(_.granting(role, member))
      case Action.RevokeOnBucket(name, role, member) =>
        change(google.bucketPolicy(name), google.setBucketPolicy(name, _))(_.revoking(role, member))
      case Action.GrantOnKey(key, role, member) =>
        change(google.keyPolicy(key), google.setKeyPolicy(key, _))(_.granting(role, member))

      case Action.IssueCredential(identity, secretName, how, held) =>
        issue(request.namespace, identity, secretName, how, held).map(Some(_))
      case Action.EndCredentials(ids) => end(ids).map(_ => None)

      case Action.MakeRole(role)                       => google.createRole(role).map(_ => None)
      case Action.SetSecretBindings(member, own, read) =>
        number().flatMap(project =>
          change(google.projectPolicy(), google.setProjectPolicy)(
            SecretAccessPlan.bindings(_, member, settings.account, project, own, read)
          )
        )
      case Action.SyncSecret(secretName, entries) =>
        sync(request.namespace, secretName, entries).map(_ => None)

  // model:start place
  /**
   * Make a storage credential and put it in the Secret. Its secret is held here, between Google
   * Cloud's answer and the one write, and nowhere else.
   */
  private def issue(
      namespace: String,
      identity: String,
      secretName: String,
      how: Issue,
      held: Int
  ): Answer[Issued] =
    google.createStorageKey(identity).left.map(limited(identity, held)).flatMap { made =>
      val entries = Map(
        AccessKeyEntry -> ankka.gcp.google.SecretBytes.of(made.key.id),
        SecretKeyEntry -> made.secret
      )
      how match
        case Issue.Offer(endOnCreated) =>
          cluster.createSecret(namespace, secretName, entries) match
            case Cluster.Created.Created =>
              end(endOnCreated).map(_ => Issued.Placed(made.key.madeAt))
            case Cluster.Created.Exists =>
              end(Vector(made.key.id)).map(_ => Issued.AlreadyThere)
        case Issue.Replace =>
          replace(namespace, secretName, entries)
          Right(Issued.Placed(made.key.madeAt))
    }
  // model:end place

  /**
   * Written until it is known to be: every pass that gives up here has spent one of the ten
   * credentials an identity may have, and writing the same one again changes nothing. A `create` is
   * never tried twice, since a conflict with its own first try would end what is in the Secret.
   */
  private def replace(
      namespace: String,
      secretName: String,
      entries: Map[String, ankka.gcp.google.SecretBytes]
  ): Unit =
    @annotation.tailrec
    def go(left: Int): Unit =
      val written =
        try
          cluster.patchSecret(namespace, secretName, entries.view.mapValues(Some(_)).toMap) match
            case Cluster.Patched.Patched => ()
            case Cluster.Patched.Absent  =>
              cluster.createSecret(namespace, secretName, entries): Unit
          None
        catch case e: ankka.gcp.cluster.ClusterError => Some(e)
      written match
        case None                => ()
        case Some(_) if left > 1 => go(left - 1)
        case Some(e)             => throw e
    go(3)

  private def end(ids: Vector[String]): Answer[Unit] =
    each(ids)(google.deactivateStorageKey).map(_ => ())

  private def limited(identity: String, held: Int)(error: GoogleError): GoogleError = error match
    case GoogleError.TooManyCredentials(_)                => GoogleError.Refused(limit(identity))
    case GoogleError.Refused(_) if held >= MaxPerIdentity => GoogleError.Refused(limit(identity))
    case other                                            => other

  private def sync(
      namespace: String,
      secretName: String,
      entries: Vector[(String, String)]
  ): Answer[Unit] =
    each(entries)((entry, id) => google.secretValue(id).map(entry -> _)).map { values =>
      val present = values.collect { case (entry, Some(value)) => entry -> value }.toMap
      cluster.createSecret(namespace, secretName, present) match
        case Cluster.Created.Created => ()
        case Cluster.Created.Exists  =>
          cluster.patchSecret(namespace, secretName, values.toMap): Unit
    }

  /**
   * Read a policy, change it, set it under the etag it was read with. A change another made in
   * between is read again, a few times, before it is left to another pass.
   */
  private def change(read: => Answer[Policy], set: Policy => Answer[Unit])(
      to: Policy => Policy
  ): Answer[Option[Issued]] =
    @annotation.tailrec
    def go(left: Int): Answer[Unit] =
      val tried = read.flatMap { now =>
        val wanted = to(now)
        if wanted == now then Right(()) else set(wanted)
      }
      tried match
        case Left(GoogleError.AlreadyExists(_)) if left > 1 => go(left - 1)
        case other                                          => other
    go(3).map(_ => None)

  private def sayOf(request: CloudRequest, error: GoogleError): Status =
    val answering = Answering(request, settings)
    error match
      case GoogleError.NotFound(message)           => answering.failed(message)
      case GoogleError.Refused(message)            => answering.failed(message)
      case GoogleError.TooManyCredentials(message) => answering.failed(message)
      case GoogleError.AlreadyExists(what)         => answering.waiting(what)
      case GoogleError.NotYet(what)                => answering.waiting(what)
      case GoogleError.Unavailable(what)           => answering.waiting(what)

  private def say(request: CloudRequest, status: Status): Next =
    val changed = !request.status.contains(status)
    if changed then write(request, status)
    if changed && status.fulfilled then
      next(Some(status)) match
        case rest => Next.Answered(rest)
    else next(Some(status))

  private def write(request: CloudRequest, status: Status): Unit =
    cluster.writeStatus(request.ref, status)
    log.info(
      "{} {}: {}{}",
      request.ref,
      request.spec.kind.text,
      status.phase.fold("")(_.toString),
      status.detail.fold("")(d => s" ($d)")
    )

  private def next(status: Option[Status]): Next =
    status.flatMap(_.phase) match
      case Some(Phase.Waiting) => Next.Soon
      case Some(Phase.Failed)  => Next.At(clock().plusMillis(settings.retryInterval.toMillis))
      case _                   =>
        status
          .flatMap(Answering.graceEnd(_, settings))
          .filter(_.isAfter(clock()))
          .fold(Next.Rest)(Next.At(_))

object Executor:

  val AccessKeyEntry: String = "ANKKA_S3_ACCESS_KEY"
  val SecretKeyEntry: String = "ANKKA_S3_SECRET_KEY"

  /** How many storage credentials Google Cloud keeps for one identity, ended ones counted. */
  val MaxPerIdentity: Int = 10

  def limit(identity: String): String =
    s"$identity already has ten storage credentials, ended ones counted; an administrator removes " +
      "ended ones before another can be issued"

  /** When a request is to be looked at again, though nobody changes it. */
  enum Next:
    /** Not until it changes. */
    case Rest
    case At(moment: Instant)

    /** It waits on something: soon, and then less and less soon. */
    case Soon

    /** It was just answered, which others may have been waiting on. */
    case Answered(then_ : Next)

  private enum Issued:
    case Placed(at: Instant)
    case AlreadyThere

  /** An answer that does not change, asked for until it is given once. */
  private final class Remembered[A](ask: () => Either[GoogleError, A]):
    private var known: Option[A]        = None
    def apply(): Either[GoogleError, A] =
      known.toRight(()).left.flatMap(_ => ask().map { a => known = Some(a); a })

  /** Every one, in order, or the first that could not be. */
  private def each[A, B, E](all: Vector[A])(f: A => Either[E, B]): Either[E, Vector[B]] =
    all.foldLeft[Either[E, Vector[B]]](Right(Vector.empty))((done, a) =>
      done.flatMap(bs => f(a).map(bs :+ _))
    )
