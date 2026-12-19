package ankka.gcp.names

import scala.util.Random

class BucketNamesSuite extends munit.FunSuite:

  test("the name ankka's page prints") {
    assertEquals(BucketNames.service("acme", "shop", "reports"), "acme-shop-reports-ae7cc739")
  }

  test("two services that join to the same text are told apart by the digest") {
    val one   = BucketNames.service("acme", "shop", "a-b")
    val other = BucketNames.service("acme", "shop-a", "b")
    assertEquals(one, s"acme-shop-a-b-${Digest.of("shop.a-b")}")
    assertEquals(other, s"acme-shop-a-b-${Digest.of("shop-a.b")}")
    assertNotEquals(one, other)
  }

  test("a named bucket carries its name after the digest") {
    assertEquals(
      BucketNames.named("acme", "shop", "listings", "photos"),
      s"acme-shop-listings-${Digest.of("shop.listings.photos")}-photos"
    )
  }

  test("a long name gives up the service first, then the project, and never the digest") {
    val service = "reports-for-the-quarterly-board-pack-and-its-appendices"
    val name    = BucketNames.service("acme", "shop", service)
    assertEquals(name.length, 63)
    assert(name.startsWith("acme-shop-reports-for"))
    assert(name.endsWith(s"-${Digest.of(s"shop.$service")}"))

    val project = "p" * 60
    val both    = BucketNames.service("acme", project, service)
    assertEquals(both.length, 63)
    assert(both.endsWith(s"p-r-${Digest.of(s"$project.$service")}"), both)

    val named = BucketNames.named("acme", project, service, "n" * 60)
    assertEquals(named.length, 63)
    assert(named.startsWith("acme-p-r-"), named)
  }

  private val random  = Random(44)
  private def label() = // a DNS label, as ankka holds a project and a service to
    val middle = Iterator.continually("abc019-".charAt(random.nextInt(7))).take(random.nextInt(60))
    s"a${middle.mkString}z"

  test("no service's bucket can have a backup bucket's name") {
    for _ <- 1 to 5000 do
      val project = label()
      val backup  = BucketNames.backup("acme", project)
      assert(backup.length <= 63, backup)
      assert(BucketNames.isBackupOf(backup, project))
      val other = BucketNames.service("acme", label(), label())
      assert(other.length <= 63, other)
      assert(!BucketNames.isBackupOf(other, project), other)
      // Even a service named to imitate one.
      val imitation = BucketNames.service("acme", project, "backup")
      assertNotEquals(imitation, backup)
    assertEquals(
      BucketNames.backup("acme", "shop"),
      s"acme-shop--backup-${Digest.of("shop")}"
    )
  }
