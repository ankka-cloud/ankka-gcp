package ankka.gcp.exec

import ankka.gcp.Settings
import ankka.gcp.cluster.{Cluster, ClusterError}
import ankka.gcp.contract.*
import ankka.gcp.google.GoogleCloud.BucketRead
import ankka.gcp.google.{GoogleCloud, GoogleError, SecretBytes}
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
              error => failing(request, error),
              observed => carryOut(request, Plan.decide(request, settings, observed, clock()))
            )

  // ── looking ───────────────────────────────────────────────────────────────

  /**
   * An error while nothing but an ending is owed is nobody's answer: the credential is in place as
   * it was said to be, and saying less would hold a service back for Google Cloud's trouble.
   */
  private def failing(request: CloudRequest, error: GoogleError): Next =
    if request.done then
      log.warn("{} has a credential still to end: {}", request.ref, error)
      Next.Soon
    else say(request, sayOf(request, error))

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
          policy  <- account match
            case None    => Right(Policy("", Vector.empty))
            case Some(_) => google.serviceAccountPolicy(own)
          ungranted <- each(bucketsOf(request)) { bucket =>
            google.bucketPolicy(bucket) match
              // Removed by an administrator since: the bucket's own request says so.
              case Left(GoogleError.NotFound(_)) => Right(None)
              case read => read.map(p => Option.when(!p.grants(Roles.ObjectUser, member))(bucket))
          }
        yield Observed.Identity(
          account,
          bound = policy.grants(Roles.WorkloadIdentityUser, workload),
          others = workloadsOf(policy).filterNot(_ == workload),
          ungranted.flatten
        )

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
          // Only an ending is owed of one already answered, and that asks nothing of its buckets.
          seen <-
            if request.done then Right(Vector.empty)
            else each(buckets)(name => bucket(name).map(name -> _))
          keys        <- if there then google.storageKeys(identity) else Right(Vector.empty)
          secretThere <-
            if inPlace then Right(false)
            else asked(cluster.secretThere(request.namespace, secretName))
        yield Observed.Credential(
          identityThere = there,
          buckets = seen,
          keys = keys,
          others = if inPlace then Vector.empty else others(request, identity),
          secretThere = secretThere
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

  private def workloadsOf(policy: Policy): Vector[String] =
    policy.bindings
      .filter(_.role == Roles.WorkloadIdentityUser)
      .flatMap(_.members)
      .filter(_.startsWith(IdentityNames.workloads(settings.account)))

  private def bucket(name: String): Answer[BucketSeen] =
    google.bucket(name).flatMap {
      case BucketRead.Absent            => Right(BucketSeen.Absent)
      case BucketRead.Forbidden(reason) => Right(BucketSeen.HeldOutside(Some(reason)))
      case BucketRead.Held(owner, held) =>
        number().flatMap { ours =>
          if owner != ours then Right(BucketSeen.HeldOutside(None))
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
            case Left(error)   => failing(now, error)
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
          policy =>
            workloadsOf(policy)
              .filterNot(_ == member)
              .foldLeft(policy)(_.revoking(Roles.WorkloadIdentityUser, _))
              .granting(Roles.WorkloadIdentityUser, member)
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
   * Cloud's answer and the write, and nowhere else. It is ended when it is known to be in no
   * Secret, and never when it may be in this one: a write nobody answered may have been made.
   */
  private def issue(
      namespace: String,
      identity: String,
      secretName: String,
      how: Issue,
      held: Int
  ): Answer[Issued] =
    for
      _    <- admitted(namespace, secretName, how)
      made <- google.createStorageKey(identity).left.map(limited(identity, held))
      entries = Map(AccessKeyEntry -> SecretBytes.of(made.key.id), SecretKeyEntry -> made.secret)
      issued <- (how match
        case Issue.Offer(_) => offer(namespace, secretName, entries)
        case Issue.Replace  => replace(namespace, secretName, entries)
      ) match
        case Put.There =>
          how match
            case Issue.Offer(endOnCreated) =>
              end(endOnCreated).map(_ => Issued.Placed(made.key.madeAt))
            case Issue.Replace => Right(Issued.Placed(made.key.madeAt))
        case Put.NotThere(None)          => end(Vector(made.key.id)).map(_ => Issued.AlreadyThere)
        case Put.NotThere(Some(refusal)) =>
          end(Vector(made.key.id)).left.foreach(error =>
            log.warn(
              "a storage credential of {} is in no Secret and still works: {}",
              identity,
              error
            )
          )
          Left(GoogleError.Refused(refusal))
        case Put.Unknown(error) => Left(GoogleError.Refused(error))
    yield issued
  // model:end place

  /**
   * Whether the Secret would take a replacement, asked before one is made: each made and not
   * written is one of the ten an identity may have.
   */
  private def admitted(namespace: String, secretName: String, how: Issue): Answer[Unit] = how match
    case Issue.Offer(_) => Right(())
    case Issue.Replace  =>
      asked(
        if cluster.tryPatch(namespace, secretName, Set(AccessKeyEntry, SecretKeyEntry)) ==
            Cluster.Patched.Absent
        then cluster.secretThere(namespace, secretName): Unit
      )

  /**
   * What the API server refuses is the request's answer; what it could not do is another pass's.
   */
  private def asked[A](call: => A): Answer[A] =
    try Right(call)
    catch case e: ClusterError if e.refused => Left(GoogleError.Refused(e.getMessage))

  /**
   * Offered once and never twice: a conflict with its own first try would end what is in the
   * Secret. With no clear answer the pass ends here, and the next finds whether the Secret is
   * there.
   */
  private def offer(namespace: String, secretName: String, entries: Map[String, SecretBytes]): Put =
    try
      cluster.createSecret(namespace, secretName, entries) match
        case Cluster.Created.Created => Put.There
        case Cluster.Created.Exists  => Put.NotThere(None)
    catch case e: ClusterError if e.refused => Put.NotThere(Some(e.getMessage))

  /** Written until it is known to be: writing the same one again changes nothing. */
  private def replace(
      namespace: String,
      secretName: String,
      entries: Map[String, SecretBytes]
  ): Put =
    @annotation.tailrec
    def go(left: Int, maybe: Boolean): Put =
      val written =
        try
          cluster.patchSecret(namespace, secretName, entries.view.mapValues(Some(_)).toMap) match
            case Cluster.Patched.Patched => Right(true)
            case Cluster.Patched.Absent  =>
              // Another's, when it exists by now, and to be written over in its turn.
              Right(
                cluster.createSecret(namespace, secretName, entries) == Cluster.Created.Created
              )
        catch case e: ClusterError => Left(e)
      written match
        case Right(true)              => Put.There
        case Right(false) if left > 1 => go(left - 1, maybe)
        case Right(false) => throw ClusterError(s"replacing $namespace/$secretName", 409)
        case Left(e) if e.refused && maybe => Put.Unknown(e.getMessage)
        case Left(e) if e.refused          => Put.NotThere(Some(e.getMessage))
        case Left(_) if left > 1           => go(left - 1, maybe = true)
        case Left(e)                       => throw e
    go(3, maybe = false)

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
    each(entries)((entry, id) => google.secretValue(id).map(entry -> _)).flatMap { values =>
      val present = values.collect { case (entry, Some(value)) => entry -> value }.toMap
      def offer() = cluster.createSecret(namespace, secretName, present)
      asked {
        if offer() == Cluster.Created.Exists &&
          cluster.patchSecret(namespace, secretName, values.toMap) == Cluster.Patched.Absent &&
          offer() == Cluster.Created.Exists
        then throw ClusterError(s"keeping the Secret $namespace/$secretName in step", 409)
      }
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

  /** Whether a credential just made is in the Secret. */
  private enum Put:
    case There

    /** It is in none: the Secret was there before, or the API server refused it, saying why. */
    case NotThere(refusal: Option[String])

    /** Refused, after a try that may have been written: it may be the one in use. */
    case Unknown(refusal: String)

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
