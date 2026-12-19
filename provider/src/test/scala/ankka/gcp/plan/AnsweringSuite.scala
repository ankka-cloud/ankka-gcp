package ankka.gcp.plan

import ankka.gcp.contract.*
import ankka.gcp.plan.Answering.Judgement
import ankka.gcp.plan.Requests.*

class AnsweringSuite extends munit.FunSuite:

  private def judge(r: CloudRequest, s: ankka.gcp.Settings = settings) =
    Answering.judge(r, s, now)
  private def answered(r: CloudRequest, s: ankka.gcp.Settings = settings): Status =
    judge(r, s) match
      case Judgement.Answer(status) => status
      case other                    => fail(s"judged $other")

  private val ready = Status(
    observedGeneration = Some(1),
    phase = Some(Phase.Ready),
    account = Some("acme-test"),
    location = Some("europe-west2"),
    providerVersion = Some("ankka-gcp 0.0.9"),
    outputs = Map("bucket" -> bucketName)
  )

  test("another provider's request is left alone, whatever it says") {
    val r = bucketRequest()
    assertEquals(judge(r.copy(spec = r.spec.copy(provider = "other"))), Judgement.Leave(None))
  }

  test("a request done as it now is, is left; one that has changed since is looked at") {
    assertEquals(judge(bucketRequest(status = Some(ready))), Judgement.Leave(None))
    assert(judge(bucketRequest(status = Some(ready), generation = 2)).isInstanceOf[Judgement.Look])
  }

  test("a request that waits or failed is looked at again though acknowledged") {
    for phase <- Vector(Phase.Waiting, Phase.Failed) do
      val status = ready.copy(phase = Some(phase))
      assert(judge(bucketRequest(status = Some(status))).isInstanceOf[Judgement.Look])
  }

  test("a kind the provider does not know is refused by its name and the provider's version") {
    val status = answered(request(Kind.Unknown("database"))())
    assertEquals(status.phase, Some(Phase.Failed))
    assertEquals(status.detail, Some("kind database is not implemented by ankka-gcp 0.1.0"))
    assertEquals(status.observedGeneration, Some(1L))
  }

  test("an account other than the one it was made in is refused for every kind, before done") {
    val elsewhere = settings.copy(account = "acme-other")
    for r <- Vector(
        bucketRequest(status = Some(ready)),
        request(Kind.Identity, status = Some(ready))("serviceAccount" -> "reports"),
        request(Kind.SecretAccess, status = Some(ready.copy(outputs = Map.empty)))()
      )
    do
      val status = answered(r, elsewhere)
      assertEquals(status.phase, Some(Phase.Failed))
      assertEquals(status.detail, Some("made in another account or location"))
      assertEquals(status.account, Some("acme-test"))
      assertEquals(status.outputs, r.status.get.outputs)
      // Tried again, it is judged as it was: nothing is looked at, and nothing new is said.
      assertEquals(answered(r.copy(status = Some(status)), elsewhere), status)
  }

  test("a location other than the one it was made in is refused for a bucket") {
    val moved =
      bucketRequest(Map("location" -> "europe-west6"), status = Some(ready), generation = 2)
    val status = answered(moved)
    assertEquals(status.detail, Some("made in another account or location"))
    assertEquals(status.location, Some("europe-west2"))
    assertEquals(answered(moved.copy(status = Some(status))), status)
  }

  test("a changed default location fails nothing that is not made in one") {
    val elsewhere = settings.copy(location = "europe-west6")
    assertEquals(judge(bucketRequest(status = Some(ready)), elsewhere), Judgement.Leave(None))
    val asks = Vector(
      request(Kind.Identity, status = Some(ready), generation = 2)("serviceAccount" -> "reports"),
      request(Kind.SecretAccess, status = Some(ready), generation = 2)(
        "identity" -> emailOf(reports)
      ),
      credentialRequest(status = Some(ready), generation = 2),
      request(Kind.SecretSync, status = Some(ready), generation = 2)(
        "secretName"      -> "s",
        "entryGeneration" -> "1"
      ),
      request(Kind.WrappingKey, status = Some(ready), generation = 2)(
        "identity" -> emailOf(reports),
        "key"      -> key
      )
    )
    for r <- asks do assert(judge(r, elsewhere).isInstanceOf[Judgement.Look], r.spec.kind.text)
  }

  test("a request never fulfilled carries no account, so a changed account does not fail it") {
    val first   = Answering(bucketRequest(), settings)
    val waiting = first.waiting("something")
    val failed  = first.failed("a reason")
    for status <- Vector(waiting, failed) do
      assertEquals(status.account, None)
      assertEquals(status.location, None)
      assertEquals(status.providerVersion, Some("ankka-gcp 0.1.0"))
      val r = bucketRequest(status = Some(status))
      assert(judge(r, settings.copy(account = "acme-other")).isInstanceOf[Judgement.Look])
  }

  test("a fulfilment says where the thing was made, from the first on") {
    val first = Answering(bucketRequest(Map("location" -> "europe-west6")), settings)
      .fulfilled(Phase.Ready, Map("bucket" -> "b"))
    assertEquals(first.account, Some("acme-test"))
    assertEquals(first.location, Some("europe-west6"))
    val later = Answering(bucketRequest(status = Some(first), generation = 2), settings)
    for status <- Vector(
        later.waiting("x"),
        later.failed("y"),
        later.fulfilled(Phase.Ready, Map.empty)
      )
    do
      assertEquals(status.account, Some("acme-test"))
      assertEquals(status.location, Some("europe-west6"))
      assertEquals(status.observedGeneration, Some(2L))
  }

  test("a failure forgets nothing of the credential in place, nor that the thing was recovered") {
    val before = ready.copy(
      credentialGeneration = Some(3),
      credentialReportedAt = Some(now),
      recovered = true
    )
    val answering = Answering(bucketRequest(status = Some(before), generation = 2), settings)
    for status <- Vector(answering.waiting("x"), answering.failed("y"), answering.moved) do
      assertEquals(status.credentialGeneration, Some(3L))
      assertEquals(status.credentialReportedAt, Some(now))
      assertEquals(status.recovered, true)
      assertEquals(status.outputs, before.outputs)
    assertEquals(answering.fulfilled(Phase.Ready, before.outputs).recovered, true)
  }

  test("a thing found is recovered unless this request answered with it or set out to make it") {
    def found(status: Option[Status]) =
      Answering(bucketRequest(status = status), settings).found("bucket")
    assertEquals(found(None), Phase.Recovered)
    val unreachable = Answering(bucketRequest(), settings).waiting("Google Cloud")
    assertEquals(found(Some(unreachable)), Phase.Recovered)
    assertEquals(found(Some(ready)), Phase.Ready)
    val making = Answering(bucketRequest(), settings).acknowledging("the bucket b", "bucket").get
    assertEquals(making.phase, Some(Phase.Waiting))
    assertEquals(making.detail, Some("making the bucket b"))
    assertEquals(found(Some(making)), Phase.Ready)
    // Whatever is said until it is made goes on saying so, once.
    val failed = Answering(bucketRequest(status = Some(making)), settings).failed("a: reason")
    assertEquals(failed.detail, Some("making the bucket b: a: reason"))
    val again = Answering(bucketRequest(status = Some(failed)), settings)
    assertEquals(again.waiting("x").detail, Some("making the bucket b: waiting on x"))
    assertEquals(again.acknowledging("the bucket b", "bucket"), None)
    assertEquals(found(Some(failed)), Phase.Ready)
  }

  test("a parameter missing, or not what it must be, is refused by its name") {
    def detail(r: CloudRequest) = answered(r).detail.get
    assertEquals(detail(request(Kind.Identity)()), "serviceAccount is missing")
    assertEquals(
      detail(bucketRequest(Map("purpose" -> "scratch"))),
      "purpose is not service or backup"
    )
    assertEquals(
      detail(bucketRequest(Map("versioning" -> "yes"))),
      "versioning is not true or false"
    )
    assertEquals(
      detail(bucketRequest(Map("softDeleteDays" -> "a week"))),
      "softDeleteDays is not a number of days"
    )
    assertEquals(
      detail(credentialRequest(buckets = "bucket" -> "")),
      "bucket is missing"
    )
    val r    = credentialRequest()
    val both = r.copy(spec = r.spec.copy(parameters = r.spec.parameters + ("buckets" -> "a,b")))
    assert(detail(both).startsWith("bucket and buckets"))
    assertEquals(
      detail(bucketRequest(Map("purpose" -> "backup", "public" -> "true"))),
      "public is not for a backup bucket"
    )
  }

  test("nothing a request writes can be read as part of a condition or an address") {
    def detail(r: CloudRequest) = answered(r).detail.get
    val injected                = """p_") || resource.name.startsWith(""""
    assert(
      detail(
        request(Kind.SecretAccess)("identity" -> emailOf(reports), "own" -> injected)
      ).startsWith("own is not")
    )
    assert(
      detail(
        request(Kind.WrappingKey)("identity" -> emailOf(reports), "key" -> s"$key:destroy?x=")
      ).startsWith("key is not")
    )
    assert(
      detail(
        request(Kind.SecretSync)(
          "secretName"      -> "s",
          "entries"         -> "A=../../x",
          "entryGeneration" -> "1"
        )
      ).startsWith("entries is not")
    )
  }

  test("an identity that is not the subject's own is refused for every kind that names one") {
    val other = emailOf(Subject("shop", "cart"))
    for r <- Vector(
        credentialRequest(identity = Some(other)),
        request(Kind.SecretAccess)("identity" -> other),
        request(Kind.WrappingKey)("identity"  -> other, "key" -> key)
      )
    do
      val status = answered(r)
      assertEquals(status.phase, Some(Phase.Failed))
      assertEquals(status.detail, Some(s"no identity $other was made for this subject"))
  }

  test("a credential's request is looked at again when its grace is over, and not before") {
    val status = ready.copy(
      outputs = Map("secretName" -> "s"),
      credentialGeneration = Some(1),
      credentialReportedAt = Some(now)
    )
    val r   = credentialRequest(status = Some(status))
    val end = now.plusSeconds(3660)
    assertEquals(Answering.judge(r, settings, end.minusSeconds(1)), Judgement.Leave(Some(end)))
    assert(Answering.judge(r, settings, end).isInstanceOf[Judgement.Look])
    val untimed = credentialRequest(status = Some(status.copy(credentialReportedAt = None)))
    assertEquals(Answering.judge(untimed, settings, end), Judgement.Leave(None))
  }
