package ankka.gcp.install

import ankka.gcp.Sources
import com.fasterxml.jackson.databind.ObjectMapper

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.sys.process.*

/** What the nightly sweep would remove, chosen by its own script from listings kept here. */
object Sweep:
  private val fixtures = Sources.root.resolve("provider/src/test/resources/sweep/marked")

  final case class Swept(exit: Int, chosen: Vector[Vector[String]], said: String, listings: Path)

  def over(change: Path => Unit = _ => ()): Swept =
    val listings = Files.createTempDirectory("sweep")
    Files
      .list(fixtures)
      .iterator
      .asScala
      .foreach(f => Files.copy(f, listings.resolve(f.getFileName.toString)))
    change(listings)
    val (out, err) = (StringBuilder(), StringBuilder())
    val exit       = Process(
      Seq("scripts/nightly/sweep.sh", "--dry-run"),
      Sources.root.toFile,
      "SWEEP_LISTING_DIR" -> listings.toString,
      "SWEEP_NOW"         -> "2026-12-19T03:00:00Z"
    ).!(ProcessLogger(l => out.append(l + "\n"): Unit, l => err.append(l + "\n"): Unit))
    Swept(
      exit,
      out.toString.linesIterator.map(_.split("\t").toVector).toVector,
      err.toString,
      listings
    )

class SweepSuite extends munit.FunSuite:

  private val made = "ak-shop-reports-ae7cc739@acme-test.iam.gserviceaccount.com"

  test("what carries a nightly run's or the provider's mark is chosen, and nothing else is") {
    val swept = Sweep.over()
    assertEquals(swept.exit, 0, swept.said)
    assertEquals(
      swept.chosen,
      Vector(
        Vector("cluster", "nightly-41", "europe-west2-a"),
        Vector("bucket", "acme-shop-reports-ae7cc739"),
        Vector("key", "GOOG1", "ACTIVE"),
        Vector("key", "GOOG2", "INACTIVE"),
        Vector("members", "project"),
        Vector("account", made),
        Vector("secret", "p_g41-shop_checkout__A"),
        Vector("image", "europe-west2-docker.pkg.dev/acme-test/nightly/ankka-gcp@sha256:old")
      )
    )
  }

  test("a policy loses the accounts that go and those gone already, and keeps everyone else") {
    val policy = ObjectMapper().readTree(
      Sweep.over().listings.resolve("project-policy.swept.json").toFile
    )
    val members = policy
      .path("bindings")
      .elements
      .asScala
      .flatMap(_.path("members").elements.asScala.map(_.asText))
      .toVector
    assertEquals(
      members,
      Vector(
        "user:a@example.test",
        "serviceAccount:provider@acme-test.iam.gserviceaccount.com"
      )
    )
    assertEquals(policy.path("etag").asText, "e")
    assertEquals(policy.path("version").asInt, 3)
  }

  test("a project not marked as the test account is refused, with nothing chosen") {
    for labels <- Vector("{}", """{"ankka-nightly":"false"}""") do
      val swept = Sweep.over(dir =>
        Files.writeString(
          dir.resolve("project.json"),
          s"""{"projectId":"x","labels":$labels}"""
        ): Unit
      )
      assertEquals(swept.exit, 1)
      assertEquals(swept.chosen, Vector.empty)
      assert(swept.said.contains("nothing is swept"), swept.said)
  }

  test("gcloud pointed at another project than the test account is refused before it lists") {
    val exit = Process(
      Seq("scripts/nightly/sweep.sh"),
      Sources.root.toFile,
      "NIGHTLY_ACCOUNT"       -> "acme-test",
      "NIGHTLY_REGISTRY"      -> "r",
      "NIGHTLY_KMS_KEY"       -> "k",
      "CLOUDSDK_CORE_PROJECT" -> "acme-production"
    ).!(ProcessLogger(_ => ()))
    assertEquals(exit, 1)
  }
