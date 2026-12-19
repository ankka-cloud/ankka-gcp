package ankka.gcp.plan

import ankka.gcp.contract.*
import ankka.gcp.names.{BucketNames, IdentityNames, Roles}
import ankka.gcp.plan.Requests.*

class BucketPlanSuite extends munit.FunSuite:

  private def decide(
      r: CloudRequest,
      seen: BucketSeen,
      there: Boolean = true,
      agent: Option[KeyAgent] = None
  ) = Plan.decide(r, settings, Observed.Bucket(seen, there, agent), now)

  private val plain = BucketSettings(
    location = "EUROPE-WEST2",
    versioning = false,
    softDeleteSeconds = 0,
    corsOrigins = Vector.empty,
    noncurrentVersionDays = None,
    kmsKey = None,
    public = false,
    labels = Map(
      "ankka-managed-by" -> "ankka-gcp",
      "ankka-project"    -> "shop",
      "ankka-service"    -> "reports",
      "ankka-purpose"    -> "service"
    )
  )
  private val user    = Action.GrantOnBucket(bucketName, Roles.ObjectUser, memberOf(reports))
  private val granted = Policy("e", Vector.empty).granting(Roles.ObjectUser, memberOf(reports))
  private val open    = granted.granting(Roles.ObjectViewer, Roles.Anyone)

  private def made(decision: Decision): BucketSettings = decision.actions.collectFirst {
    case Action.MakeBucket(_, settings) => settings
  }.get

  test("a bucket that is not there is said to be in the making, made as asked and granted") {
    val asked = bucketRequest(
      Map(
        "location"              -> "europe-west6",
        "versioning"            -> "true",
        "softDeleteDays"        -> "7",
        "corsOrigins"           -> "https://a.test,https://b.test",
        "noncurrentVersionDays" -> "30"
      )
    )
    val decision = decide(asked, BucketSeen.Absent)
    val wanted   = plain.copy(
      location = "EUROPE-WEST6",
      versioning = true,
      softDeleteSeconds = 604800,
      corsOrigins = Vector("https://a.test", "https://b.test"),
      noncurrentVersionDays = Some(30)
    )
    decision.actions match
      case Vector(Action.Acknowledge(status), Action.MakeBucket(name, settings), `user`) =>
        assertEquals(status.detail, Some(s"making the bucket $bucketName"))
        assertEquals(name, bucketName)
        assertEquals(settings, wanted)
      case other => fail(s"does $other")
    assertEquals(said(decision).phase, Some(Phase.Ready))
    assertEquals(
      said(decision).outputs,
      Map(
        "bucket"   -> bucketName,
        "endpoint" -> "https://storage.googleapis.com",
        "region"   -> "auto"
      )
    )
  }

  test("a bucket found as asked is left as it is; only what differs is changed") {
    val same = decide(bucketRequest(), BucketSeen.Ours(plain, granted))
    assertEquals(same.actions, Vector.empty)
    assertEquals(said(same).phase, Some(Phase.Recovered))
    val begun = Answering(bucketRequest(), settings).acknowledging("the bucket b", "bucket")
    assertEquals(
      said(decide(bucketRequest(status = begun), BucketSeen.Ours(plain, granted))).phase,
      Some(Phase.Ready)
    )
    val changed =
      decide(bucketRequest(Map("softDeleteDays" -> "30")), BucketSeen.Ours(plain, granted))
    assertEquals(
      changed.actions,
      Vector(Action.ChangeBucket(bucketName, plain.copy(softDeleteSeconds = 2592000)))
    )
  }

  test("a bucket found in another place is never moved") {
    val decision = decide(bucketRequest(), BucketSeen.Ours(plain.copy(location = "EU"), granted))
    assertEquals(decision.actions, Vector.empty)
    assertEquals(said(decision).detail, Some("made in another account or location"))
  }

  test("a name held outside the account is refused by name, and nothing is granted on it") {
    val decision = decide(bucketRequest(), BucketSeen.HeldOutside(None))
    assertEquals(decision.actions, Vector.empty)
    assertEquals(
      said(decision).detail,
      Some(s"the bucket name $bucketName is held outside this account")
    )
    // A role the provider lacks is refused in the same way, and only the reason tells.
    assertEquals(
      said(decide(bucketRequest(), BucketSeen.HeldOutside(Some("no storage.buckets.get")))).detail,
      Some(
        s"the bucket name $bucketName is held outside this account (Google Cloud says: no storage.buckets.get)"
      )
    )
  }

  test(
    "a bucket labelled for another subject is refused; one with no label is taken and labelled"
  ) {
    val others = plain.copy(labels = plain.labels + ("ankka-service" -> "cart"))
    assertEquals(
      said(decide(bucketRequest(), BucketSeen.Ours(others, granted))).phase,
      Some(Phase.Failed)
    )
    assertEquals(
      decide(bucketRequest(), BucketSeen.Ours(plain.copy(labels = Map.empty), granted)).actions,
      Vector(Action.ChangeBucket(bucketName, plain))
    )
  }

  test("the subject's identity is granted when it is there, and waited for by nobody when not") {
    val none = Policy("e", Vector.empty)
    assertEquals(decide(bucketRequest(), BucketSeen.Ours(plain, none)).actions, Vector(user))
    val without = decide(bucketRequest(), BucketSeen.Ours(plain, none), there = false)
    assertEquals(without.actions, Vector.empty)
    assertEquals(said(without).fulfilled, true)
  }

  test("a bucket that is not public is closed, whatever it was") {
    assertEquals(made(decide(bucketRequest(), BucketSeen.Absent)).public, false)
    assertEquals(
      decide(bucketRequest(), BucketSeen.Ours(plain.copy(public = true), open)).actions,
      Vector(
        Action.RevokeOnBucket(bucketName, Roles.ObjectViewer, Roles.Anyone),
        Action.ChangeBucket(bucketName, plain)
      )
    )
  }

  private val photos = Map("name" -> "photos", "public" -> "true")

  test("a named bucket is named by its own rule, and a public one opened and addressed") {
    val name     = BucketNames.named("acme", "shop", "reports", "photos")
    val decision = decide(bucketRequest(photos), BucketSeen.Absent)
    assertEquals(
      decision.actions.drop(1),
      Vector(
        Action.MakeBucket(name, plain.copy(public = true)),
        Action.GrantOnBucket(name, Roles.ObjectUser, memberOf(reports)),
        Action.GrantOnBucket(name, Roles.ObjectViewer, Roles.Anyone)
      )
    )
    assertEquals(
      said(decision).outputs("publicUrl"),
      s"https://storage.googleapis.com/$name"
    )
    val closed = decide(
      bucketRequest(photos + ("public" -> "false")),
      BucketSeen.Ours(plain.copy(public = true), open)
    )
    assert(!said(closed).outputs.contains("publicUrl"))
  }

  test("an empty name prefix is the cloud account's id") {
    val decision = decide(bucketRequest(Map("namePrefix" -> "")), BucketSeen.Absent)
    assertEquals(
      said(decision).outputs("bucket"),
      BucketNames.service("acme-test", "shop", "reports")
    )
  }

  test("a backup bucket has its own name, and says whose and what it is") {
    val decision =
      decide(bucketRequest(Map("purpose" -> "backup"), subject = database), BucketSeen.Absent)
    assertEquals(said(decision).outputs("bucket"), backupName)
    assertEquals(
      made(decision).labels,
      plain.labels ++ Map("ankka-service" -> "", "ankka-purpose" -> "backup")
    )
  }

  test("a bucket with a key is made after Cloud Storage may use the key, and encrypts with it") {
    val asked = bucketRequest(Map("kmsKey" -> key))
    val agent = KeyAgent("agent@x", mayUse = false)
    val first = decide(asked, BucketSeen.Absent, agent = Some(agent)).actions
    val grant =
      Action.GrantOnKey(key, Roles.EncrypterDecrypter, IdentityNames.member("agent@x"))
    assertEquals(first(1), grant)
    assertEquals(first(2), Action.MakeBucket(bucketName, plain.copy(kmsKey = Some(key))))
    val able = decide(asked, BucketSeen.Absent, agent = Some(agent.copy(mayUse = true))).actions
    assert(!able.contains(grant))
  }
