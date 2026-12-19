package ankka.gcp.exec

import ankka.gcp.cluster.{Cluster, ClusterError}
import ankka.gcp.contract.*
import ankka.gcp.exec.Executor.Next
import ankka.gcp.fake.*
import ankka.gcp.google.{Call, GoogleError, SecretBytes}
import ankka.gcp.names.{IdentityNames, Roles}
import ankka.gcp.plan.Requests
import ankka.gcp.plan.Requests.*

/** What the executor does between a decision and its answer, where the decision cannot see. */
class ExecutorSuite extends munit.FunSuite:

  /** A cluster whose patches fail as many times as asked. */
  final class Flaky(held: FakeCluster) extends Cluster:
    export held.{createSecret, request, requests, secretThere, watch, writeStatus}
    var failing: Int = 0

    /** What a patch is answered, and whether only once it is meant. */
    var refusing: Option[Int]                                                            = None
    var onlyWhenMeant: Boolean                                                           = false
    def tryPatch(namespace: String, name: String, entries: Set[String]): Cluster.Patched =
      if !onlyWhenMeant then
        refusing.foreach(code => throw ClusterError("patching the Secret", code))
      held.tryPatch(namespace, name, entries)
    var beforePatch: () => Unit = () => ()

    /** What each patch in turn is answered, though the first of them is written all the same. */
    var answering: List[Int] = Nil
    def patchSecret(
        namespace: String,
        name: String,
        entries: Map[String, Option[SecretBytes]]
    ): Cluster.Patched =
      if failing > 0 then
        failing -= 1
        throw ClusterError("patching", 503)
      refusing.foreach(code => throw ClusterError("patching the Secret", code))
      beforePatch()
      answering match
        case code :: rest =>
          if rest.nonEmpty then held.patchSecret(namespace, name, entries): Unit
          answering = rest
          throw ClusterError("patching the Secret", code)
        case Nil => held.patchSecret(namespace, name, entries)

  private class Here:
    val clock: Clock            = Clock(Requests.now)
    val google: FakeGoogleCloud = FakeGoogleCloud("acme-test", clock)
    val cluster: FakeCluster    = FakeCluster(clock)
    val flaky: Flaky            = Flaky(cluster)
    val executor: Executor      = Executor(settings, google, flaky, () => clock.now())

    def write(r: CloudRequest): Ref =
      cluster.write(r.ref, r.spec)
      r.ref
    def pass(r: CloudRequest): Next     = executor.pass(write(r))
    def status(r: CloudRequest): Status =
      cluster.request(r.ref).flatMap(_.status).getOrElse(fail("no status"))
    def ready(): Unit =
      pass(identity)
      pass(bucketRequest())
      assert(status(identity).fulfilled && status(bucketRequest()).fulfilled)

  private val identity = request(Kind.Identity)("serviceAccount" -> "reports")
  private val email    = emailOf(reports)

  test("a first credential taken by its Secret ends every other the identity has") {
    val here = Here()
    import here.*
    ready()
    val spare = google.issue(email)
    pass(credentialRequest())
    assertEquals(google.keysOf(email).map(k => k.id -> k.active).head, spare.id -> false)
    assertEquals(google.keysOf(email).count(_.active), 1)
    val held = cluster.secrets(namespace -> "reports-cloud-storage")
    assert(google.signer(held("ANKKA_S3_ACCESS_KEY"), held("ANKKA_S3_SECRET_KEY")).isDefined)
  }

  test("an offer a Secret refuses ends only the credential just made") {
    val here = Here()
    import here.*
    ready()
    val inSecret = google.issue(email)
    cluster.beforeCreate =
      () => cluster.secrets(namespace -> "reports-cloud-storage") = Map("a" -> "b")
    pass(credentialRequest())
    assertEquals(google.keysOf(email).map(_.active), Vector(true, false))
    assert(inSecret.active)
    assertEquals(status(credentialRequest()).credentialReportedAt, None)
  }

  test("a service account Google Cloud does not show yet is waited for, and then used") {
    val here = Here()
    import here.*
    ready()
    google.readsBehind = 1
    assertEquals(pass(credentialRequest()), Next.Soon)
    assertEquals(status(credentialRequest()).phase, Some(Phase.Waiting))
    assertEquals(google.keys.size, 0)
    executor.pass(credentialRequest().ref)
    assertEquals(status(credentialRequest()).phase, Some(Phase.Ready))
  }

  test(
    "a bucket is granted to an identity its own request has answered for, though not shown yet"
  ) {
    val here = Here()
    import here.*
    pass(identity)
    google.readsBehind = 1
    pass(bucketRequest())
    assert(google.buckets(bucketName).policy.grants(Roles.ObjectUser, memberOf(reports)))
  }

  test("an account there before, but not shown yet, is recovered and not called this request's") {
    val here = Here()
    import here.*
    pass(identity)
    cluster.delete(identity.ref)
    google.readsBehind = 1
    assertEquals(pass(identity), Next.Soon)
    assertEquals(status(identity).phase, Some(Phase.Waiting))
    assert(!status(identity).detail.get.startsWith("making "), s"${status(identity)}")
    executor.pass(identity.ref)
    assertEquals(status(identity).phase, Some(Phase.Recovered))
    assertEquals(google.accounts.size, 1)
  }

  test("an account this request set out to make before it stopped stays its own") {
    val here = Here()
    import here.*
    google.after = call => if call == Call.CreateServiceAccount then throw Stopped()
    // Not `intercept`, which lets what nothing may catch go by.
    val stopped =
      try
        pass(identity)
        false
      catch case _: Stopped => true
    assert(stopped)
    google.after = _ => ()
    google.readsBehind = 1
    executor.pass(identity.ref)
    executor.pass(identity.ref)
    assertEquals(status(identity).phase, Some(Phase.Ready))
  }

  test("whichever of the identity and the bucket is second, the grant is made") {
    for first <- Vector(identity, bucketRequest()) do
      val here = Here()
      import here.*
      pass(first)
      pass(if first == identity then bucketRequest() else identity)
      assert(google.buckets(bucketName).policy.grants(Roles.ObjectUser, memberOf(reports)))
  }

  private val raised = credentialRequest(credential = 2)

  test("a replacement the API server will not take at once is written again, not made again") {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest())
    flaky.failing = 2
    pass(raised)
    assertEquals(google.keysOf(email).size, 2)
    assertEquals(status(raised).credentialGeneration, Some(2L))
  }

  test("a replacement whose Secret somebody removed makes the Secret") {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest())
    cluster.secrets.clear()
    pass(raised)
    assertEquals(cluster.secrets.size, 1)
    assertEquals(status(raised).credentialGeneration, Some(2L))
  }

  test("the limit of ten is told from another refusal by how many the identity has") {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest())
    google.lacking = Set("storage.hmacKeys.create")
    pass(raised)
    assert(status(raised).detail.get.contains("storage.hmacKeys.create"))
    for _ <- google.keysOf(email).size until 10 do google.issue(email).active = false
    executor.pass(raised.ref)
    assertEquals(status(raised).detail, Some(Executor.limit(email)))
    assertEquals(status(raised).credentialGeneration, Some(1L))
  }

  test("a policy another changes between the read and the write is read again") {
    val here = Here()
    import here.*
    pass(identity)
    var raced = false
    google.after = call =>
      if call == Call.GetBucketPolicy && !raced then
        raced = true
        val bucket = google.buckets(bucketName)
        bucket.policy = bucket.policy.granting("roles/x", "user:a").copy(etag = "another's")
    pass(bucketRequest())
    val policy = google.buckets(bucketName).policy
    assert(policy.grants(Roles.ObjectUser, memberOf(reports)))
    assert(policy.grants("roles/x", "user:a"))
    assertEquals(status(bucketRequest()).phase, Some(Phase.Ready))
  }

  test("a failure that says the same again writes nothing, and is due at the retry interval") {
    val here = Here()
    import here.*
    google.lacking = Set("storage.buckets.create")
    val due = Next.At(clock.now().plusSeconds(300))
    assertEquals(pass(bucketRequest()), due)
    val written = cluster.statuses.size
    assertEquals(executor.pass(bucketRequest().ref), due)
    assertEquals(cluster.statuses.size, written)
  }

  test("a request that is gone, or fulfilled, asks nothing of Google Cloud") {
    val here = Here()
    import here.*
    assertEquals(executor.pass(Ref("nowhere", "gone")), Next.Rest)
    pass(bucketRequest())
    val asked = google.calls.size
    assertEquals(executor.pass(bucketRequest().ref), Next.Rest)
    assertEquals(google.calls.size, asked)
  }

  test("a fulfilled credential is due when the one before it is to end") {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest()) match
      case Next.Answered(Next.At(moment)) =>
        assertEquals(moment, google.keys.last.madeAt.plusSeconds(3660))
      case other => fail(s"$other")
  }

  test("a key Google Cloud does not hold is refused in its words, and none is made") {
    val here = Here()
    import here.*
    pass(identity)
    val asked = request(Kind.WrappingKey)("identity" -> email, "key" -> key)
    pass(asked)
    assertEquals(status(asked).phase, Some(Phase.Failed))
    assert(status(asked).detail.get.contains("not found"))
    assertEquals(google.wrappingKeys.size, 0)
  }

  test("a value that cannot be read stops the pass before the Secret is written") {
    val here = Here()
    import here.*
    val asked = request(Kind.SecretSync, database)(
      "secretName"      -> "checkout",
      "entries"         -> "A=p_shop_c__A",
      "entryGeneration" -> "1"
    )
    google.trouble = Some(GoogleError.Unavailable("Google Cloud, which cannot be reached"))
    assertEquals(pass(asked), Next.Soon)
    assertEquals(cluster.secrets.size, 0)
  }

  test("an identity held for another is not acted on") {
    val here = Here()
    import here.*
    google.createServiceAccount(IdentityNames.id(reports), "ankka-gcp elsewhere shop/reports")
    pass(identity)
    assertEquals(status(identity).phase, Some(Phase.Failed))
    assertEquals(google.accounts(email).policy.bindings, Vector.empty)
  }

  // ── what an outage, or a refusal that lasts, must not do ──────────────────

  test("a credential long in place is left as it is when Google Cloud cannot be asked about it") {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest())
    val before = status(credentialRequest())
    clock.pass(java.time.Duration.ofDays(2))
    for trouble <- Vector(
        GoogleError.Unavailable("Google Cloud, which cannot be reached"),
        GoogleError.Refused("a role was taken away")
      )
    do
      google.trouble = Some(trouble)
      assertEquals(executor.pass(credentialRequest().ref), Next.Soon)
      assertEquals(status(credentialRequest()), before)
    // Nor when what it was made for has gone: there is nothing to end, and nothing new to say.
    google.trouble = None
    google.buckets.clear()
    google.readsBehind = 1
    executor.pass(credentialRequest().ref)
    assertEquals(status(credentialRequest()), before)
  }

  test("a Secret the API server will not change costs no credential, and the status says so") {
    for code <- Vector(403, 422) do
      val here = Here()
      import here.*
      ready()
      pass(credentialRequest())
      flaky.refusing = Some(code)
      for _ <- 1 to 12 do pass(raised)
      assertEquals(google.keysOf(email).size, 1)
      assert(google.keysOf(email).head.active)
      assertEquals(status(raised).phase, Some(Phase.Failed))
      assert(status(raised).detail.get.contains(code.toString), s"${status(raised)}")
      assertEquals(status(raised).credentialGeneration, Some(1L))
      flaky.refusing = None
      executor.pass(raised.ref)
      assertEquals(status(raised).credentialGeneration, Some(2L))
  }

  test("the credential before ends at its grace though another cannot be made") {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest())
    pass(raised)
    for _ <- google.keysOf(email).size until 10 do google.issue(email).active = false
    val again = credentialRequest(credential = 3)
    pass(again)
    assertEquals(status(again).phase, Some(Phase.Failed))
    assert(google.keysOf(email).head.active)
    clock.pass(java.time.Duration.ofSeconds(3700))
    executor.pass(again.ref)
    assert(!google.keysOf(email).head.active)
    assert(google.keysOf(email)(1).active, "the one in the Secret")
  }

  test("a Secret that goes between the offer and the patch is made, not said to be") {
    val here = Here()
    import here.*
    val asked = request(Kind.SecretSync, database)(
      "secretName"      -> "checkout",
      "entries"         -> "A=p_shop_c__A",
      "entryGeneration" -> "1"
    )
    val held = google.Secret()
    held.versions = Vector(Some("one"))
    google.secrets("p_shop_c__A") = held
    cluster.secrets(namespace -> "checkout") = Map("A" -> "old")
    flaky.beforePatch = () => cluster.secrets.clear()
    pass(asked)
    assertEquals(cluster.secrets.get(namespace -> "checkout"), Some(Map("A" -> "one")))
  }

  test("a ServiceAccount the request no longer names can no longer act as the identity") {
    val here = Here()
    import here.*
    pass(identity)
    pass(request(Kind.Identity)("serviceAccount" -> "renamed"))
    val members = google.accounts(email).policy.bindings.flatMap(_.members)
    assertEquals(members, Vector(s"serviceAccount:acme-test.svc.id.goog[$namespace/renamed]"))
  }

  test(
    "a credential the API server refuses only when it is written is ended, and not left working"
  ) {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest())
    flaky.refusing = Some(422)
    flaky.onlyWhenMeant = true
    assertEquals(pass(raised), Next.At(clock.now().plusSeconds(300)))
    assertEquals(google.keysOf(email).map(_.active), Vector(true, false))
    assertEquals(status(raised).phase, Some(Phase.Failed))
  }

  private def inSecret(here: Here): Boolean =
    val held = here.cluster.secrets(namespace -> "reports-cloud-storage")
    here.google.signer(held("ANKKA_S3_ACCESS_KEY"), held("ANKKA_S3_SECRET_KEY")).isDefined

  test("a replacement written though nobody said so is not ended by a refusal that follows") {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest())
    flaky.answering = List(0, 403)
    pass(raised)
    assertEquals(status(raised).phase, Some(Phase.Failed))
    assert(inSecret(here), "the storage credential in the Secret was ended")
    assertEquals(google.keysOf(email).count(_.active), 2)
  }

  test("a Secret that is gone and may not be made costs no credential") {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest())
    cluster.secrets.clear()
    cluster.refusingCreate = Some(403)
    for _ <- 1 to 12 do pass(raised)
    assertEquals(google.keysOf(email).size, 1)
    assertEquals(status(raised).phase, Some(Phase.Failed))
  }

  test("a Secret another makes while a replacement is being put there is written over") {
    val here = Here()
    import here.*
    ready()
    pass(credentialRequest())
    cluster.secrets.clear()
    cluster.beforeCreate = () =>
      cluster.secrets(namespace -> "reports-cloud-storage") = Map("ANKKA_S3_ACCESS_KEY" -> "x")
    pass(raised)
    assertEquals(status(raised).credentialGeneration, Some(2L))
    assert(inSecret(here), "what the status says is in place is not")
  }

  test("the credential before ends at its grace though a bucket is missing, or refused") {
    for lost <- Vector(true, false) do
      val here = Here()
      import here.*
      ready()
      pass(credentialRequest())
      pass(raised)
      clock.pass(java.time.Duration.ofSeconds(3700))
      if lost then google.buckets.clear()
      else
        val bucket = google.buckets(bucketName)
        bucket.settings = bucket.settings.copy(labels = Map("ankka-project" -> "another"))
      pass(credentialRequest(credential = 3))
      assert(!status(credentialRequest()).fulfilled)
      assertEquals(google.keysOf(email).map(_.active), Vector(false, true))
  }
