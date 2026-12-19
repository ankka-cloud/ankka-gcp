package ankka.gcp.plan

import ankka.gcp.Settings
import ankka.gcp.contract.CloudRequest
import ankka.gcp.plan.Answering.Judgement

import java.time.Instant

/**
 * What to do about a request: a pure function of the request, the installation's settings and what
 * was observed. Every rule of the contract is decided here or in `Answering`; nothing here reaches
 * anything.
 */
object Plan:

  def decide(
      request: CloudRequest,
      settings: Settings,
      observed: Observed,
      now: Instant
  ): Decision =
    Answering.judge(request, settings, now) match
      case Judgement.Leave(_)       => Decision(Vector.empty, Report.Nothing)
      case Judgement.Answer(status) => Decision(Vector.empty, Report.Say(status))
      case Judgement.Look(ask)      =>
        val answering = Answering(request, settings)
        (ask, observed) match
          case (a: Ask.Identity, o: Observed.Identity) =>
            IdentityPlan.decide(request, settings, answering, a, o)
          case (a: Ask.Bucket, o: Observed.Bucket) =>
            BucketPlan.decide(request, settings, answering, a, o)
          case (a: Ask.BucketCredential, o: Observed.Credential) =>
            CredentialPlan.decide(request, settings, answering, a, o, now)
          case (a: Ask.SecretAccess, o: Observed.SecretAccess) =>
            SecretAccessPlan.decide(settings, answering, a, o)
          case (a: Ask.SecretSync, Observed.SecretSync) =>
            SecretSyncPlan.decide(answering, a)
          case (a: Ask.WrappingKey, o: Observed.WrappingKey) =>
            WrappingKeyPlan.decide(answering, a, o)
          case _ =>
            throw IllegalArgumentException(
              s"${request.ref} is ${request.spec.kind.text} and ${observed.getClass.getName} was observed"
            )

  private[plan] def say(status: ankka.gcp.contract.Status): Decision =
    Decision(Vector.empty, Report.Say(status))
