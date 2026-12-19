package ankka.gcp.plan

import ankka.gcp.contract.*
import ankka.gcp.names.Roles
import ankka.gcp.plan.Requests.*

class WrappingKeyPlanSuite extends munit.FunSuite:

  private val keyring = Subject("platform", "keyring")
  private def decide(there: Boolean, mayUse: Boolean, identity: String = emailOf(keyring)) =
    Plan.decide(
      request(Kind.WrappingKey, keyring)("identity" -> identity, "key" -> key),
      settings,
      new Observed.WrappingKey(there, mayUse),
      now
    )

  test("the subject's own identity is granted the key when it has not been") {
    val decision = decide(there = true, mayUse = false)
    assertEquals(
      decision.actions,
      Vector(Action.GrantOnKey(key, Roles.EncrypterDecrypter, memberOf(keyring)))
    )
    assertEquals(said(decision).outputs, Map("key" -> key))
    assertEquals(decide(there = true, mayUse = true).actions, Vector.empty)
  }

  test("another's identity, and one nobody made, are refused") {
    for identity <- Vector(emailOf(Subject("shop", "cart")), "someone@x.iam.gserviceaccount.com") do
      val decision = decide(there = true, mayUse = false, identity)
      assertEquals(decision.actions, Vector.empty)
      assertEquals(
        said(decision).detail,
        Some(s"no identity $identity was made for this subject")
      )
  }

  test("the subject's own, not there yet, is waited for") {
    assertEquals(said(decide(there = false, mayUse = false)).phase, Some(Phase.Waiting))
  }
