package ankka.gcp.plan

import ankka.gcp.contract.*
import ankka.gcp.names.Roles
import ankka.gcp.plan.Requests.*

class SecretAccessPlanSuite extends munit.FunSuite:

  private val me      = memberOf(reports)
  private val creator = Roles.SecretCreator.name("acme-test")
  private val owner   = Roles.SecretOwner.name("acme-test")

  private def bind(policy: Policy, own: String*)(read: String*): Policy =
    SecretAccessPlan.bindings(policy, me, "acme-test", 42, own.toVector, read.toVector)
  private def under(title: String, prefixes: String*) =
    Some(Condition(title, Roles.underPrefixes(42, prefixes.toVector)))

  // Another service that reads the same project's entries, and bindings that are nobody's here.
  private val another = "serviceAccount:ak-another@x"
  private val others  = Vector(
    Binding("roles/owner", Vector("user:a@x")),
    Binding(Roles.SecretAccessor, Vector(me), Some(Condition("an administrator's", "true"))),
    Binding(creator, Vector(another)),
    Binding(Roles.SecretAccessor, Vector(another), under("ankka-read", "p_shop_"))
  )
  private val before = Policy("e", others)

  test("to own is to make anything and keep what is under the prefixes; to read is to read") {
    val policy = bind(Policy("e", Vector.empty), "s_a_")("p_shop_")
    assertEquals(
      policy.bindings,
      Vector(
        Binding(creator, Vector(me)),
        Binding(owner, Vector(me), under("ankka-own", "s_a_")),
        Binding(Roles.SecretAccessor, Vector(me), under("ankka-read", "p_shop_"))
      )
    )
  }

  test("several prefixes are one binding") {
    val policy = bind(Policy("e", Vector.empty), "s_b_", "s_a_")()
    assertEquals(
      policy.bindings.last,
      Binding(owner, Vector(me), under("ankka-own", "s_a_", "s_b_"))
    )
  }

  test("a binding another already has is joined, as Google Cloud would merge it") {
    val policy = bind(before, "s_a_")("p_shop_")
    assertEquals(policy.bindings(2), Binding(creator, Vector(another, me)))
    assertEquals(
      policy.bindings(3),
      Binding(Roles.SecretAccessor, Vector(another, me), under("ankka-read", "p_shop_"))
    )
  }

  test("what is no longer asked is taken away, and nobody else's is touched") {
    val granted = bind(before, "s_a_")("p_shop_")
    assertEquals(bind(granted)(), before)
    assertEquals(bind(granted, "s_a_")().bindings.take(2), others.take(2))
    assertEquals(bind(granted, "s_a_")().bindings(3), others(3))
  }

  test("what is already so changes nothing") {
    val granted = bind(before, "s_a_")("p_shop_")
    assertEquals(bind(granted, "s_a_")("p_shop_"), granted)
  }

  private def decide(observed: Observed.SecretAccess) = Plan.decide(
    request(Kind.SecretAccess)("identity" -> emailOf(reports), "own" -> "s_a_", "read" -> ""),
    settings,
    observed,
    now
  )

  test("the roles are made when the project has none, and left when it does") {
    val missing  = Vector(Roles.SecretCreator, Roles.SecretOwner)
    val decision = decide(new Observed.SecretAccess(true, missing, 42, before))
    assertEquals(
      decision.actions,
      missing.map(Action.MakeRole(_)) :+ Action.SetSecretBindings(me, Vector("s_a_"), Vector.empty)
    )
    assertEquals(said(decision).outputs, Map.empty[String, String])
    val settled = decide(new Observed.SecretAccess(true, Vector.empty, 42, bind(before, "s_a_")()))
    assertEquals(settled.actions, Vector.empty)
    assertEquals(said(settled).phase, Some(Phase.Ready))
  }

  test("the subject's own identity is waited for when it is not there yet") {
    val decision = decide(new Observed.SecretAccess(false, Vector.empty, 42, before))
    assertEquals(decision.actions, Vector.empty)
    assertEquals(said(decision).detail, Some(s"waiting on the identity ${emailOf(reports)}"))
  }
