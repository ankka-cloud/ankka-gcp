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

  /** A whole sweep with a `gcloud` that lists the fixtures and removes as it is told to answer. */
  private def swept(answer: String): (Int, Vector[String], String) =
    val here = Files.createTempDirectory("gcloud")
    val log  = here.resolve("log")
    val stub = here.resolve("gcloud")
    Files.writeString(
      stub,
      s"""#!/usr/bin/env bash
         |fixtures=${Sources.root.resolve("provider/src/test/resources/sweep/marked")}
         |case "$$*" in
         |  "projects describe"*) cat $$fixtures/project.json ;;
         |  "container clusters list"*) cat $$fixtures/clusters.json ;;
         |  "storage buckets list"*) cat $$fixtures/buckets.json ;;
         |  "iam service-accounts list"*) cat $$fixtures/accounts.json ;;
         |  "storage hmac list"*) cat $$fixtures/keys.json ;;
         |  "secrets list"*) cat $$fixtures/secrets.json ;;
         |  "artifacts docker images list"*) cat $$fixtures/images.json ;;
         |  "projects get-iam-policy"*) cat $$fixtures/project-policy.json ;;
         |  "kms keys get-iam-policy"*) cat $$fixtures/key-policy.json ;;
         |  *) echo "$$*" >> $log; $answer ;;
         |esac
         |""".stripMargin
    )
    stub.toFile.setExecutable(true): Unit
    val said = StringBuilder()
    val exit = Process(
      Seq("scripts/nightly/sweep.sh"),
      Sources.root.toFile,
      "PATH"                  -> s"$here:${sys.env("PATH")}",
      "NIGHTLY_ACCOUNT"       -> "acme-test",
      "NIGHTLY_REGISTRY"      -> "r",
      "NIGHTLY_KMS_KEY"       -> "k",
      "CLOUDSDK_CORE_PROJECT" -> "acme-test"
    ).!(ProcessLogger(l => said.append(l + "\n"): Unit))
    val done = if Files.exists(log) then Files.readAllLines(log).asScala.toVector else Vector.empty
    (exit, done, said.toString)

  test("each thing chosen is removed, a credential before the account it is of") {
    val (exit, done, said) = swept("exit 0")
    assertEquals(exit, 0, said)
    def at(what: String) = done.indexWhere(_.startsWith(what))
    assert(
      done.contains("storage rm --recursive gs://acme-shop-reports-ae7cc739 --quiet"),
      s"$done"
    )
    assert(done.contains("storage hmac update GOOG1 --deactivate"), s"$done")
    assert(!done.contains("storage hmac update GOOG2 --deactivate"), s"$done")
    assert(at("storage hmac delete GOOG1") < at(s"iam service-accounts delete $made"), s"$done")
    assert(!done.exists(d => d.contains("billing-export") || d.contains("ak-by-hand")), s"$done")
  }

  test("what is gone already is swept; what cannot be removed fails the sweep, and says so") {
    val (gone, _, said) = swept(
      """case "$*" in *set-iam-policy*) ;; *) echo 'HTTPError 400: Key is already deleted.' >&2; exit 1 ;; esac"""
    )
    assertEquals(gone, 0, said)
    val (refused, _, why) = swept("echo 'PERMISSION_DENIED' >&2; exit 1")
    assertNotEquals(refused, 0)
    assert(why.contains("PERMISSION_DENIED"), why)
  }

  test("a policy that is not set is not a thing that is gone") {
    val refusal         = "echo 'INVALID_ARGUMENT: Service account x does not exist.' >&2; exit 1"
    val (exit, _, said) = swept(s"""case "$$*" in *set-iam-policy*) $refusal ;; esac""")
    assertNotEquals(exit, 0, said)
    assert(said.contains("could not remove a members"), said)
  }
