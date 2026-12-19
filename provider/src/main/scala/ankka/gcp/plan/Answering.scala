package ankka.gcp.plan

import ankka.gcp.Settings
import ankka.gcp.contract.{CloudRequest, Kind, Phase, Status}
import ankka.gcp.names.{BucketNames, IdentityNames}

import java.time.Instant
import java.time.temporal.ChronoUnit

/** What is said of a request whatever its kind, given the status it already carries. */
final class Answering(request: CloudRequest, settings: Settings):

  private val before: Status = request.status.getOrElse(Status())

  /** The email of the one identity this request's subject has. */
  val ownIdentity: String = IdentityNames.emailOf(request.spec.subject, settings.account)

  /** Where a bucket is asked for: the request's location, or the installation's. */
  def askedLocation: String =
    request.spec.parameters.get("location").filter(_.nonEmpty).getOrElse(settings.location)

  /**
   * Every field the answer keeps from before: where the thing was made, which credential is in
   * place and since when, and that it was recovered. A failure says what went wrong, never less
   * than was known.
   */
  private def kept: Status = before.copy(
    observedGeneration = Some(request.generation),
    detail = None,
    providerVersion = Some(settings.version)
  )

  /**
   * `making <thing>`, when that was said and the thing has not been answered for since. It stays in
   * front of whatever is said until the thing is, so that what is found later is known to be this
   * request's own.
   */
  private val making: Option[String] =
    before.detail.filter(_ => !before.fulfilled).filter(_.startsWith(Answering.Making)).map { d =>
      d.indexOf(": ") match
        case -1 => d
        case i  => d.take(i)
    }

  private def unfinished(text: String): String = making.fold(text)(m => s"$m: $text")

  def waiting(on: String): Status =
    kept.copy(phase = Some(Phase.Waiting), detail = Some(unfinished(s"waiting on $on")))

  def failed(reason: String): Status =
    kept.copy(phase = Some(Phase.Failed), detail = Some(unfinished(reason)))

  def moved: Status =
    kept.copy(phase = Some(Phase.Failed), detail = Some(Answering.Moved))

  /**
   * Said before a thing is made, when nothing said so far would tell it from one that was already
   * there.
   */
  def acknowledging(thing: String, output: String): Option[Status] =
    Option.when(making.isEmpty && !before.outputs.contains(output))(
      kept.copy(phase = Some(Phase.Waiting), detail = Some(s"${Answering.Making}$thing"))
    )

  /**
   * What to say of a thing found in place: `Recovered` when this request neither answered with it
   * before nor set out to make it.
   */
  def found(output: String): Phase =
    if making.isEmpty && !before.outputs.contains(output) then Phase.Recovered else Phase.Ready

  def fulfilled(phase: Phase, outputs: Map[String, String]): Status = kept.copy(
    phase = Some(phase),
    recovered = before.recovered || phase == Phase.Recovered,
    account = before.account.orElse(Some(settings.account)),
    location = before.location.orElse(
      Some(if request.spec.kind == Kind.Bucket then askedLocation else settings.location)
    ),
    outputs = outputs
  )

object Answering:

  val Moved: String = "made in another account or location"

  val BackupRefused: String = "a backup bucket is granted only to its project's database"

  private val Making = "making "

  /** What is known of a request before anything is looked at. */
  enum Judgement:
    /** Nothing to do, until a moment when there is any. */
    case Leave(again: Option[Instant])
    case Answer(status: Status)
    case Look(ask: Ask)

  def judge(request: CloudRequest, settings: Settings, now: Instant): Judgement =
    import Judgement.*
    val answering = Answering(request, settings)
    val status    = request.status
    val moved     = status.exists(s =>
      s.account.exists(_ != settings.account) ||
        (request.spec.kind == Kind.Bucket && s.location.exists(_ != answering.askedLocation))
    )
    if request.spec.provider != settings.provider then Leave(None)
    else if moved then Answer(answering.moved)
    else if request.done && !graceOver(request, settings, now) then
      Leave(status.flatMap(graceEnd(_, settings)))
    else
      request.spec.kind match
        case Kind.Unknown(name) =>
          Answer(answering.failed(s"kind $name is not implemented by ${settings.version}"))
        case _ =>
          Ask
            .of(request.spec)
            .flatMap(ask => refusal(request, settings, ask).toLeft(ask))
            .fold(reason => Answer(answering.failed(reason)), Look(_))

  /**
   * An identity a request names must be the one its own subject has, or a request could reach what
   * another's identity holds. A backup bucket is refused in the contract's words.
   */
  private def refusal(request: CloudRequest, settings: Settings, ask: Ask): Option[String] =
    val subject = request.spec.subject
    val own     = IdentityNames.emailOf(subject, settings.account)
    val named   = ask match
      case Ask.SecretAccess(identity, _, _)     => Some(identity)
      case Ask.BucketCredential(_, identity, _) => Some(identity)
      case Ask.WrappingKey(identity, _)         => Some(identity)
      case _                                    => None
    val backup = ask match
      case Ask.BucketCredential(buckets, _, _) =>
        buckets.exists(BucketNames.isBackupOf(_, subject.project))
      case _ => false
    if backup && (subject.service.nonEmpty || !named.contains(own)) then Some(BackupRefused)
    else
      named.collect {
        case other if other != own => s"no identity $other was made for this subject"
      }

  /**
   * A minute beyond the rotation grace, for the provider's clock against Google Cloud's, whose time
   * a report carries.
   */
  val GraceMarginSeconds: Long = 60

  /**
   * When the credentials before the one in place are ended, if the status says since when it is.
   */
  def graceEnd(status: Status, settings: Settings): Option[Instant] =
    status.credentialReportedAt
      .filter(_ => status.credentialGeneration.isDefined)
      .map(
        _.plus(settings.rotationGrace.toMillis, ChronoUnit.MILLIS).plusSeconds(GraceMarginSeconds)
      )

  def graceOver(request: CloudRequest, settings: Settings, now: Instant): Boolean =
    request.spec.kind == Kind.BucketCredential &&
      request.status.flatMap(graceEnd(_, settings)).exists(!now.isBefore(_))
