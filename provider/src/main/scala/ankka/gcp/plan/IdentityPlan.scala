package ankka.gcp.plan

import ankka.gcp.Settings
import ankka.gcp.contract.{CloudRequest, Phase}
import ankka.gcp.names.{IdentityNames, Roles}

/** A service account for the subject, that the request's ServiceAccount and no other may act as. */
object IdentityPlan:

  val Output: String = "identity"

  def decide(
      request: CloudRequest,
      settings: Settings,
      answering: Answering,
      ask: Ask.Identity,
      observed: Observed.Identity
  ): Decision =
    val subject     = request.spec.subject
    val id          = IdentityNames.id(subject)
    val email       = answering.ownIdentity
    val description = IdentityNames.description(request.namespace, subject)

    observed.account match
      case Some(held) if held.description != description =>
        Plan.say(
          answering.failed(s"the service account $id is held for another: ${held.description}")
        )
      case account =>
        val making =
          if account.isDefined then Vector.empty
          else
            answering
              .acknowledging(s"the service account $id", Output)
              .map(Action.Acknowledge(_))
              .toVector :+
              Action.MakeIdentity(id, description)
        val binding = Option.when(!observed.bound || observed.others.nonEmpty)(
          Action.BindServiceAccount(
            email,
            IdentityNames.workload(settings.account, request.namespace, ask.serviceAccount)
          )
        )
        val granting = observed.ungranted.map(
          Action.GrantOnBucket(_, Roles.ObjectUser, IdentityNames.member(email))
        )
        val phase = if account.isDefined then answering.found(Output) else Phase.Ready
        Decision(
          making ++ binding ++ granting,
          Report.Say(
            answering.fulfilled(
              phase,
              Map(
                Output                      -> email,
                "serviceAccountAnnotations" -> s"${IdentityNames.Annotation}=$email"
              )
            )
          )
        )
