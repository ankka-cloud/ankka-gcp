package ankka.gcp.plan

import ankka.gcp.contract.*
import ankka.gcp.names.{IdentityNames, Roles}
import ankka.gcp.plan.Requests.*

class IdentityPlanSuite extends munit.FunSuite:

  private def r(status: Option[Status] = None) =
    request(Kind.Identity, status = status)("serviceAccount" -> "reports")
  private def decide(request: CloudRequest, observed: Observed.Identity) =
    Plan.decide(request, settings, observed, now)

  private val email   = emailOf(reports)
  private val ours    = ServiceAccount(email, s"ankka-gcp $namespace shop/reports")
  private val making  = Action.MakeIdentity(IdentityNames.id(reports), ours.description)
  private val binding = Action.BindServiceAccount(
    email,
    s"serviceAccount:acme-test.svc.id.goog[$namespace/reports]"
  )
  private val absent: Observed.Identity =
    new Observed.Identity(None, false, Vector.empty, Vector.empty)
  private val held: Observed.Identity =
    new Observed.Identity(Some(ours), true, Vector.empty, Vector.empty)

  test("an account that is not there is said to be in the making, made and bound") {
    val decision = decide(r(), absent)
    decision.actions match
      case Vector(Action.Acknowledge(status), `making`, `binding`) =>
        assertEquals(status.phase, Some(Phase.Waiting))
        assert(status.detail.get.startsWith("making "))
      case other => fail(s"does $other")
    assertEquals(said(decision).phase, Some(Phase.Ready))
    assertEquals(
      said(decision).outputs,
      Map(
        "identity"                  -> email,
        "serviceAccountAnnotations" -> s"iam.gke.io/gcp-service-account=$email"
      )
    )
  }

  test("one that was there before the request is recovered; the request's own is ready") {
    assertEquals(said(decide(r(), held)).phase, Some(Phase.Recovered))
    assertEquals(decide(r(), held).actions, Vector.empty)
    val trouble = Answering(r(), settings).waiting("Google Cloud")
    assertEquals(said(decide(r(Some(trouble)), held)).phase, Some(Phase.Recovered))
    val begun = Answering(r(), settings).acknowledging("the service account x", "identity")
    assertEquals(said(decide(r(begun), held)).phase, Some(Phase.Ready))
    assertEquals(decide(r(begun), absent).actions, Vector(making, binding))
  }

  test("an account held for another subject is refused, and nothing is done to it") {
    val other    = ours.copy(description = "someone's")
    val decision =
      decide(r(), new Observed.Identity(Some(other), false, Vector.empty, Vector.empty))
    assertEquals(decision.actions, Vector.empty)
    assertEquals(said(decision).phase, Some(Phase.Failed))
    assert(said(decision).detail.get.contains(IdentityNames.id(reports)))
  }

  test("the binding and the buckets already made are granted when they are missing") {
    assertEquals(decide(r(), held.copy(bound = false)).actions, Vector(binding))
    assertEquals(decide(r(), held.copy(others = Vector("another"))).actions, Vector(binding))
    assertEquals(
      decide(r(), held.copy(ungranted = Vector("b"))).actions,
      Vector(Action.GrantOnBucket("b", Roles.ObjectUser, memberOf(reports)))
    )
  }
