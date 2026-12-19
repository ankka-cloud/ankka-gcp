package ankka.gcp.plan

import ankka.gcp.contract.Phase
import ankka.gcp.names.{IdentityNames, Roles}

/** That an identity may wrap and unwrap with the installation's key. The provider makes no key. */
object WrappingKeyPlan:
  def decide(answering: Answering, ask: Ask.WrappingKey, observed: Observed.WrappingKey): Decision =
    if !observed.identityThere then Plan.say(answering.waiting(s"the identity ${ask.identity}"))
    else
      Decision(
        Option
          .when(!observed.mayUse)(
            Action.GrantOnKey(
              ask.key,
              Roles.EncrypterDecrypter,
              IdentityNames.member(ask.identity)
            )
          )
          .toVector,
        Report.Say(answering.fulfilled(Phase.Ready, Map("key" -> ask.key)))
      )
