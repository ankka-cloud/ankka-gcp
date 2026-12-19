package ankka.gcp.plan

import ankka.gcp.contract.*
import ankka.gcp.names.{BucketNames, Roles}
import ankka.gcp.plan.Requests.*

import java.time.Instant

class CredentialPlanSuite extends munit.FunSuite:

  private def bucket(subject: Subject = reports, purpose: Purpose = Purpose.Service) =
    BucketSeen.Ours(
      BucketSettings(
        "EU",
        false,
        0,
        Vector.empty,
        None,
        None,
        false,
        BucketPlan.Labels(subject, purpose)
      ),
      Policy("e", Vector.empty).granting(Roles.ObjectUser, memberOf(subject))
    )
  private val ungranted = bucket() match
    case BucketSeen.Ours(s, _) => BucketSeen.Ours(s, Policy("e", Vector.empty))
    case other                 => other

  private val held: Observed.Credential = new Observed.Credential(
    identityThere = true,
    buckets = Vector(bucketName -> bucket()),
    keys = Vector.empty,
    others = Vector.empty,
    secretThere = false
  )
  private def key(n: Int, at: Instant, active: Boolean = true) = StorageKey(s"k$n", at, active)
  private def decide(r: CloudRequest, o: Observed.Credential, at: Instant = now) =
    Plan.decide(r, settings, o, at)

  private def issue(how: Issue, held: Int = 0) =
    Action.IssueCredential(emailOf(reports), "reports-cloud-storage", how, held)

  // ── the first credential ──────────────────────────────────────────────────

  test("a secret already there is left alone, and nothing is said of when") {
    val decision =
      decide(credentialRequest(), held.copy(secretThere = true, keys = Vector(key(1, now))))
    assertEquals(decision.actions, Vector.empty)
    val status = said(decision)
    assertEquals(status.phase, Some(Phase.Ready))
    assertEquals(status.credentialGeneration, Some(1L))
    assertEquals(status.credentialReportedAt, None)
    assertEquals(status.outputs, Map("secretName" -> "reports-cloud-storage"))
  }

  test(
    "a secret not there is offered one, and every other working credential ends if it is taken"
  ) {
    val keys     = Vector(key(1, now), key(2, now, active = false), key(3, now))
    val decision = decide(credentialRequest(), held.copy(keys = keys))
    assertEquals(decision.actions, Vector(issue(Issue.Offer(Vector("k1", "k3")), 3)))
    decision.report match
      case Report.OnIssue(placed, already) =>
        assertEquals(placed(now).credentialReportedAt, Some(now))
        assertEquals(placed(now).credentialGeneration, Some(1L))
        assertEquals(already.credentialReportedAt, None)
        assertEquals(already.credentialGeneration, Some(1L))
      case other => fail(s"says $other")
  }

  test("a request that waited, or failed, before its first credential is still offered one") {
    val answering = Answering(credentialRequest(), settings)
    for status <- Vector(answering.waiting("the bucket"), answering.failed("why")) do
      decide(credentialRequest(status = Some(status)), held).actions match
        case Vector(Action.IssueCredential(_, _, Issue.Offer(_), _)) => ()
        case other                                                   => fail(s"does $other")
  }

  test("a credential generation of none is the first") {
    val decision = decide(credentialRequest(credential = 0), held.copy(secretThere = true))
    assertEquals(said(decision).credentialGeneration, Some(1L))
  }

  test("what is not there yet is waited on by its name, and no credential is made") {
    val noIdentity = decide(credentialRequest(), held.copy(identityThere = false))
    assertEquals(said(noIdentity).detail, Some(s"waiting on the identity ${emailOf(reports)}"))
    val noBucket =
      decide(credentialRequest(), held.copy(buckets = Vector(bucketName -> BucketSeen.Absent)))
    assertEquals(said(noBucket).detail, Some(s"waiting on the bucket $bucketName"))
    for d <- Vector(noIdentity, noBucket) do
      assertEquals(d.actions, Vector.empty)
      assertEquals(said(d).phase, Some(Phase.Waiting))
  }

  test("a bucket made for another subject, or by nobody known, is refused") {
    val other = bucket(Subject("shop", "cart"))
    for seen <- Vector(other, BucketSeen.HeldOutside(None)) do
      val decision = decide(credentialRequest(), held.copy(buckets = Vector(bucketName -> seen)))
      assertEquals(decision.actions, Vector.empty)
      assertEquals(
        said(decision).detail,
        Some(s"the bucket $bucketName was not made for this subject")
      )
  }

  // ── a replacement ─────────────────────────────────────────────────────────

  private def placed(generation: Long, at: Option[Instant] = Some(now)) = Some(
    Status(
      observedGeneration = Some(1),
      phase = Some(Phase.Ready),
      account = Some("acme-test"),
      credentialGeneration = Some(generation),
      credentialReportedAt = at,
      outputs = Map("secretName" -> "reports-cloud-storage")
    )
  )
  private val later = now.plusSeconds(86400)

  test("a raised credential generation writes another over the first, and ends nothing yet") {
    val r        = credentialRequest(placed(1), credential = 2, generation = 2)
    val decision = decide(r, held.copy(keys = Vector(key(1, now))), now.plusSeconds(60))
    assertEquals(decision.actions, Vector(issue(Issue.Replace, 1)))
    decision.report match
      case Report.OnIssue(placed, _) =>
        assertEquals(placed(later).credentialGeneration, Some(2L))
        assertEquals(placed(later).credentialReportedAt, Some(later))
      case other => fail(s"says $other")
  }

  private val rotated = credentialRequest(placed(2, Some(later)), credential = 2)
  private val end     = later.plusSeconds(3660)
  private val three   = Vector(key(1, now), key(2, later), key(3, later.plusSeconds(5)))

  test("the one before ends at the grace and a minute, and not a second sooner") {
    assertEquals(
      decide(rotated, held.copy(keys = three), end.minusSeconds(1)).actions,
      Vector.empty
    )
    val decision = decide(rotated, held.copy(keys = three), end)
    assertEquals(decision.actions, Vector(Action.EndCredentials(Vector("k1"))))
    assertEquals(decision.report, Report.Nothing)
  }

  test("one already ended is not ended again, and with none to end nothing is done") {
    val ended = three.updated(0, key(1, now, active = false))
    assertEquals(decide(rotated, held.copy(keys = ended), end).actions, Vector.empty)
  }

  test("with no time reported, nothing is ended") {
    val r = credentialRequest(placed(2, None), credential = 2, generation = 2)
    assertEquals(decide(r, held.copy(keys = three), end).actions, Vector.empty)
  }

  // ── who holds the identity ────────────────────────────────────────────────

  private val other = Holder(Ref(namespace, "zz"), now.plusSeconds(1), inPlace = false)

  test("of two requests for one identity, the one with a credential in place holds it") {
    val decision =
      decide(credentialRequest(), held.copy(others = Vector(other.copy(inPlace = true))))
    assertEquals(decision.actions, Vector.empty)
    assertEquals(said(decision).phase, Some(Phase.Failed))
    assert(said(decision).detail.get.contains(s"$namespace/zz"))
    // The holder's own replacement is never refused for the other.
    val r = credentialRequest(placed(1), credential = 2, generation = 2)
    assertEquals(
      decide(r, held.copy(others = Vector(other.copy(inPlace = true)))).actions,
      Vector(issue(Issue.Replace))
    )
  }

  test("with none in place, the older holds it, and then the lesser name") {
    def refused(h: Holder) =
      !decide(credentialRequest(), held.copy(others = Vector(h))).report
        .isInstanceOf[Report.OnIssue]
    assert(!refused(other))
    assert(refused(other.copy(createdAt = now.minusSeconds(1))))
    assert(!refused(other.copy(createdAt = now)))
    assert(refused(other.copy(createdAt = now, ref = Ref(namespace, "aa"))))
  }

  // ── several buckets ───────────────────────────────────────────────────────

  private val exports = BucketNames.named("acme", "shop", "reports", "exports")
  private val both    = "buckets" -> s"$bucketName,$exports"

  test("one credential is granted on every bucket named") {
    val seen     = Vector(bucketName -> ungranted, exports -> ungranted)
    val decision = decide(credentialRequest(buckets = both), held.copy(buckets = seen))
    assertEquals(
      decision.actions.take(2),
      Vector(bucketName, exports).map(
        Action.GrantOnBucket(_, Roles.ObjectUser, memberOf(reports))
      )
    )
    assertEquals(decision.actions.size, 3)
  }

  test("a bucket named later is granted, with no credential made and the same one in place") {
    val r        = credentialRequest(placed(1), generation = 2, buckets = both)
    val seen     = Vector(bucketName -> bucket(), exports -> ungranted)
    val decision = decide(r, held.copy(buckets = seen, keys = Vector(key(1, now))))
    assertEquals(
      decision.actions,
      Vector(Action.GrantOnBucket(exports, Roles.ObjectUser, memberOf(reports)))
    )
    assertEquals(said(decision).credentialGeneration, Some(1L))
    assertEquals(said(decision).credentialReportedAt, Some(now))
    assertEquals(said(decision).observedGeneration, Some(2L))
  }

  test("one bucket of another subject among several refuses them all") {
    val seen = Vector(bucketName -> bucket(), exports -> bucket(Subject("shop", "cart")))
    val d    = decide(credentialRequest(buckets = both), held.copy(buckets = seen))
    assertEquals(d.actions, Vector.empty)
    assertEquals(said(d).phase, Some(Phase.Failed))
  }

  // ── a backup bucket ───────────────────────────────────────────────────────

  private val backup = held.copy(buckets = Vector(backupName -> bucket(database, Purpose.Backup)))
  private val words  = Some("a backup bucket is granted only to its project's database")

  test("a backup bucket's credential is made for its project's database") {
    val r = credentialRequest(subject = database, buckets = "bucket" -> backupName)
    assert(decide(r, backup).report.isInstanceOf[Report.OnIssue])
  }

  test("a backup bucket's credential is refused to anyone else, in the contract's words") {
    val requests = Vector(
      // The project's own request, naming a service's identity or another project's database's.
      credentialRequest(
        subject = database,
        buckets = "bucket" -> backupName,
        identity = Some(emailOf(reports))
      ),
      credentialRequest(
        subject = database,
        buckets = "bucket" -> backupName,
        identity = Some(emailOf(Subject("bank")))
      ),
      // A service's request, naming its own.
      credentialRequest(buckets = "bucket" -> backupName),
      // Another project's database, which its own name does not give away.
      credentialRequest(subject = Subject("bank"), buckets = "bucket" -> backupName)
    )
    for r <- requests do
      val decision = decide(r, backup)
      assertEquals(decision.actions, Vector.empty)
      assertEquals(said(decision).detail, words)
  }
