package ankka.gcp.plan

import ankka.gcp.contract.*
import ankka.gcp.plan.Requests.*

class SecretSyncPlanSuite extends munit.FunSuite:

  private def asked(entries: String) = request(Kind.SecretSync, database)(
    "secretName"      -> "checkout",
    "entries"         -> entries,
    "entryGeneration" -> "7"
  )
  private def decide(r: CloudRequest) = Plan.decide(r, settings, Observed.SecretSync, now)

  test("each entry is paired with where its value is, and the generation is answered as asked") {
    val decision = decide(asked("A=p_shop_c__A,B_2=p_shop_c__B"))
    assertEquals(
      decision.actions,
      Vector(Action.SyncSecret("checkout", Vector("A" -> "p_shop_c__A", "B_2" -> "p_shop_c__B")))
    )
    assertEquals(said(decision).outputs, Map("entryGeneration" -> "7"))
  }

  test("an entry that is no pair is refused by the parameter's name") {
    val status = said(decide(asked("A=p_shop_c__A,B")))
    assertEquals(status.phase, Some(Phase.Failed))
    assertEquals(status.detail, Some("entries is not a list of NAME=id"))
  }
