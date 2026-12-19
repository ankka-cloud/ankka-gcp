package ankka.gcp.fake

import ankka.gcp.google.GoogleError
import ankka.gcp.names.{IdentityNames, Roles}
import ankka.gcp.plan.{Binding, BucketSettings, Condition, Policy}

/**
 * The stand-in refuses what Google Cloud refuses, so no other suite passes on one that does not.
 */
class FakeGoogleCloudSuite extends munit.FunSuite:

  private val closed =
    BucketSettings("EUROPE-WEST2", false, 0, Vector.empty, None, None, false, Map.empty)

  private def cloud() =
    val google = FakeGoogleCloud("acme-test", Clock())
    google.createServiceAccount("ak-a", "a")
    google
  private val email  = IdentityNames.email("ak-a", "acme-test")
  private val member = IdentityNames.member(email)

  test("a storage credential signs until it is ended, and only with its own secret") {
    val google = cloud()
    val key    = google.createStorageKey(email).toOption.get
    val secret = String(key.secret.bytes)
    assertEquals(google.signer(key.key.id, secret), Some(member))
    assertEquals(google.signer(key.key.id, "another"), None)
    google.deactivateStorageKey(key.key.id)
    assertEquals(google.signer(key.key.id, secret), None)
  }

  test("an eleventh storage credential is refused, ended ones counted") {
    val google = cloud()
    for _ <- 1 to 10 do
      google.createStorageKey(email).foreach(k => google.deactivateStorageKey(k.key.id))
    assert(google.createStorageKey(email).left.exists {
      case GoogleError.TooManyCredentials(_) => true
      case _                                 => false
    })
  }

  test("a role under a condition reaches the names it admits, and grants no list") {
    val google    = cloud()
    val condition = Condition("t", Roles.underPrefixes(google.number, Vector("p_shop_")))
    google.setProjectPolicy(
      google.policy.adding(Binding(Roles.SecretAccessor, Vector(member), Some(condition)))
    )
    val access = "secretmanager.versions.access"
    assert(google.mayWithSecret(member, access, "p_shop_x"))
    assert(!google.mayWithSecret(member, access, "p_bank_x"))
    assert(!google.mayWithSecret(member, "secretmanager.versions.add", "p_shop_x"))
    assert(!google.may(member, "secretmanager.secrets.list"))
  }

  test("a bucket is closed to anyone until it is public and granted to them") {
    val google = cloud()
    google.createBucket("b", closed)
    val granted = google.bucketPolicy("b").toOption.get.granting(Roles.ObjectViewer, Roles.Anyone)
    assert(google.setBucketPolicy("b", granted).isLeft)
    assert(!google.mayWithBucket(Roles.Anyone, "storage.objects.get", "b"))
    google.changeBucket("b", closed.copy(public = true))
    assert(!google.mayWithBucket(Roles.Anyone, "storage.objects.get", "b"))
    assert(google.setBucketPolicy("b", granted).isRight)
    assert(google.mayWithBucket(Roles.Anyone, "storage.objects.get", "b"))
    assert(!google.mayWithBucket(Roles.Anyone, "storage.objects.create", "b"))
  }

  test("an old etag, a member that does not exist and a place there is not are refused") {
    val google = cloud()
    google.createBucket("b", closed)
    val read = google.bucketPolicy("b").toOption.get
    assert(google.setBucketPolicy("b", read.granting(Roles.ObjectUser, member)).isRight)
    assert(google.setBucketPolicy("b", read.granting(Roles.ObjectUser, member)).isLeft)
    val now = google.bucketPolicy("b").toOption.get
    assert(
      google.setBucketPolicy("b", now.granting(Roles.ObjectUser, "serviceAccount:ak-none@x")).isLeft
    )
    assert(google.createBucket("c", closed.copy(location = "ATLANTIS")).isLeft)
    assert(google.createBucket("d", closed.copy(softDeleteSeconds = 86400)).isLeft)
  }

  test("a policy's other bindings are left as they were") {
    val other  = Binding("roles/x", Vector("user:a"), Some(Condition("t", "e", Some("d"))))
    val policy = Policy("e", Vector(other, Binding("roles/y", Vector("user:b", "user:c"))))
    assertEquals(policy.granting("roles/y", "user:d").revoking("roles/y", "user:d"), policy)
    assertEquals(policy.granting("roles/x", "user:a").bindings.size, 3)
    assertEquals(policy.revoking("roles/x", "user:a"), policy)
  }
