package ankka.gcp.plan

import ankka.gcp.contract.Phase

/**
 * A Secret kept in step with entries the cloud account holds. The platform raises the entry
 * generation on every change, so nothing here watches the account.
 */
object SecretSyncPlan:
  def decide(answering: Answering, ask: Ask.SecretSync): Decision =
    Decision(
      Vector(Action.SyncSecret(ask.secretName, ask.entries)),
      Report.Say(
        answering.fulfilled(Phase.Ready, Map("entryGeneration" -> ask.entryGeneration.toString))
      )
    )
