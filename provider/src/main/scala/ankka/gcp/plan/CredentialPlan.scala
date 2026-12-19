package ankka.gcp.plan

import ankka.gcp.Settings
import ankka.gcp.contract.{CloudRequest, Phase}
import ankka.gcp.names.{IdentityNames, Roles}

import java.time.Instant

/**
 * A storage credential, written once into a Secret the provider cannot read.
 *
 * Which credential is in the Secret follows from the status and from when Google Cloud made each,
 * and from nothing remembered: `models/credential/credential.qnt` is the protocol, and finds the
 * orders of events that end the wrong one when a Secret found already there is reported with a
 * time.
 */
object CredentialPlan:

  def decide(
      request: CloudRequest,
      settings: Settings,
      answering: Answering,
      ask: Ask.BucketCredential,
      observed: Observed.Credential,
      now: Instant
  ): Decision =
    val subject = request.spec.subject
    val member  = IdentityNames.member(answering.ownIdentity)
    val wanted  = request.spec.credentialGeneration.max(1L)
    val inPlace = request.status.flatMap(_.credentialGeneration)
    val ready   = answering.fulfilled(Phase.Ready, Map("secretName" -> ask.secretName))

    val refused = observed.buckets.collectFirst {
      case (_, BucketSeen.Ours(held, _))
          if held.labels.get(BucketPlan.Labels.Purpose).contains(Purpose.Backup.text) &&
            !(subject.service.isEmpty && BucketPlan.madeFor(held.labels, subject)) =>
        Answering.BackupRefused
      case (name, BucketSeen.Ours(held, _)) if !BucketPlan.madeFor(held.labels, subject) =>
        s"the bucket $name was not made for this subject"
      case (name, BucketSeen.HeldOutside(reason)) =>
        s"the bucket $name was not made for this subject${BucketSeen.because(reason)}"
    }
    val missing =
      if !observed.identityThere then Some(s"the identity ${ask.identity}")
      else observed.buckets.collectFirst { case (name, BucketSeen.Absent) => s"the bucket $name" }
    val holder = Option.when(inPlace.isEmpty)(holderBefore(request, observed.others)).flatten

    val granting: Vector[Action] = observed.buckets.collect {
      case (name, BucketSeen.Ours(_, policy)) if !policy.grants(Roles.ObjectUser, member) =>
        Action.GrantOnBucket(name, Roles.ObjectUser, member)
    }
    def ended = endedBy(request, settings, observed.keys, now) match
      case Vector() => Vector.empty
      case ids      => Vector(Action.EndCredentials(ids))
    def issue(how: Issue) =
      Action.IssueCredential(ask.identity, ask.secretName, how, observed.keys.size)

    // Answered as it is asked: what is left is to end what came before, and to say nothing new.
    if request.done then Decision(ended, Report.Nothing)
    else if refused.isDefined then Decision(ended, Report.Say(answering.failed(refused.get)))
    else if missing.isDefined then Decision(ended, Report.Say(answering.waiting(missing.get)))
    else if holder.isDefined then
      Plan.say(
        answering.failed(
          s"the identity ${ask.identity} already has the storage credential of ${holder.get.ref}"
        )
      )
    else
      // model:start issue
      inPlace match
        case None if observed.secretThere =>
          // Nothing was put in place, so nothing says since when: a time here would let a later pass
          // take the newest credential before it for the one in the Secret.
          Decision(
            granting,
            Report.Say(ready.copy(credentialGeneration = Some(wanted), credentialReportedAt = None))
          )
        case None =>
          Decision(
            granting :+ issue(Issue.Offer(observed.keys.filter(_.active).map(_.id))),
            Report.OnIssue(
              placed = at =>
                ready.copy(credentialGeneration = Some(wanted), credentialReportedAt = Some(at)),
              alreadyThere =
                ready.copy(credentialGeneration = Some(wanted), credentialReportedAt = None)
            )
          )
        case Some(generation) if generation < wanted =>
          val replaced = (at: Instant) =>
            ready.copy(credentialGeneration = Some(wanted), credentialReportedAt = Some(at))
          // What the one in place replaced ends at its own grace, whether or not another can be made.
          Decision(
            (ended ++ granting) :+ issue(Issue.Replace),
            Report.OnIssue(replaced, ready)
          )
        case Some(_) => Decision(ended ++ granting, Report.Say(ready))
      // model:end issue

  // model:start ended
  /**
   * The credentials to end now: once the grace is over, every working one made before the one in
   * place, which is the newest made no later than the report says. One made after it was never
   * written, or is about to be reported; either way it is not this report's to end.
   */
  def endedBy(
      request: CloudRequest,
      settings: Settings,
      keys: Vector[StorageKey],
      now: Instant
  ): Vector[String] =
    if !Answering.graceOver(request, settings, now) then Vector.empty
    else
      val reported = request.status.flatMap(_.credentialReportedAt)
      val placed   = keys.filter(k => reported.exists(!k.madeAt.isAfter(_))).maxByOption(_.madeAt)
      placed.toVector.flatMap(p =>
        keys.filter(k => k.active && k.madeAt.isBefore(p.madeAt)).map(_.id)
      )
  // model:end ended

  /**
   * The request that already holds the identity, if this one does not: one with a credential in
   * place, or, when none has, the oldest.
   */
  private def holderBefore(request: CloudRequest, others: Vector[Holder]): Option[Holder] =
    def age(h: Holder) = (h.createdAt, h.ref.toString)
    others
      .filter(_.inPlace)
      .minByOption(age)
      .orElse(
        others
          .minByOption(age)
          .filter(h =>
            Ordering[(Instant, String)].lt(age(h), (request.createdAt, request.ref.toString))
          )
      )
