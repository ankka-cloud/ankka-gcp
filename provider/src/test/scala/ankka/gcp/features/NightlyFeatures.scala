package ankka.gcp.features

import ankka.gcp.Sources
import ankka.gcp.install.Sweep
import ankka.testkit.GherkinSuite
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory

import java.nio.file.Files
import scala.jdk.CollectionConverters.*
import scala.sys.process.*

/** `features/nightly/`: what can be held to the workflow and its scripts as they are written. */
class NightlyFeatures extends GherkinSuite("../features/nightly"):

  override protected def ranOutside: Map[String, String] =
    val runs = "the nightly workflow itself"
    Map(
      "the nightly run holds the cloud provider to ankka's scenarios at the ankka version it implements" ->
        s"$runs, steps `ankka's scenarios` and `What passed, what failed and what was not run`",
      "the nightly run sweeps what earlier runs left before it starts" ->
        s"$runs, step `Sweep what earlier runs left`; SweepSuite holds what it chooses",
      "the nightly run removes its cluster when it ends, whatever the result" ->
        s"$runs, step `Remove this run's cluster`; .github/workflows-check.py holds its condition",
      "the test account is named nowhere in the repository" ->
        s"$runs, step `The repository names nothing of the test account`, which knows its names"
    )

  private lazy val workflow: JsonNode =
    ObjectMapper(YAMLFactory()).readTree(
      Files.readString(Sources.root.resolve(".github/workflows/nightly.yml"))
    )
  private lazy val steps: Vector[JsonNode] =
    workflow.at("/jobs/nightly/steps").elements.asScala.toVector
  private def step(name: String): JsonNode =
    steps.find(_.path("name").asText == name).getOrElse(fail(s"no step '$name'"))
  private lazy val started: Set[String] =
    workflow.path("on").properties.asScala.map(_.getKey).toSet

  Given("the test account, named by the repository's variables") { () =>
    val named =
      workflow.path("env").properties.asScala.filter(_.getKey.startsWith("NIGHTLY_")).toVector
    assertEquals(named.size, 9)
    // What names the project is hidden from a public log; where it is, is not a name.
    val (places, names) =
      named.partition(v => Set("NIGHTLY_LOCATION", "NIGHTLY_ZONE")(v.getKey))
    places.foreach(v => assertEquals(v.getValue.asText, s"$${{ vars.${v.getKey} }}"))
    names.foreach(v => assertEquals(v.getValue.asText, s"$${{ secrets.${v.getKey} }}"))
  }

  // ── this repository's own scenarios ───────────────────────────────────────

  Given("the cloud provider built from the commit under test") { () =>
    assert(step("The image of the commit under test").path("run").asText.contains("$IMAGE"))
    assert(workflow.at("/env/IMAGE").asText.endsWith(":${{ github.sha }}"))
  }
  private def position(name: String): Int = steps.indexOf(step(name))
  Given("the platform's cloud provider scenarios have run") { () =>
    assert(step("ankka's scenarios").path("run").asText.contains("*CloudProviderClusterFeatures"))
    assert(position("ankka's scenarios") > position("Install"))
  }
  private val own = "This repository's scenarios"
  When("the nightly run goes on") { () =>
    assert(position(own) > position("ankka's scenarios"))
    // On, though ankka's failed: one night shows everything that is wrong.
    assertEquals(
      step(own).path("if").asText,
      "always() && steps.install.outcome == 'success'"
    )
  }
  Then(
    "it runs every scenario of this repository about a fulfilment that can be run in a cluster and a cloud account, against that cloud provider in the test account"
  ) { () =>
    val run = step(own).path("run").asText
    assert(run.contains("-Dankka.gcp.external=") && run.contains("*FulfilmentCloudFeatures"), run)
    assert(!run.contains("features.only"), run)
  }
  Then("it names each scenario it does not run, with the reason") { () =>
    val left = FulfilmentCloudFeatures.leftOut ++ FulfilmentCloudFeatures.rowsLeftOut
    assertEquals(left.size, 12)
    assert(left.values.forall(_.nonEmpty))
    assert(position("What passed, what failed and what was not run") > position(own))
  }
  Then("each outcome is checked in Google Cloud itself, not in what the cloud provider said") {
    () =>
      val world = Sources
        .under("provider/src/test/scala/ankka/gcp/features")
        .collectFirst { case (file, source) if file.endsWith("/CloudWorld.scala") => source }
        .get
      for what <- Vector("objectAct", "secretAct", "wraps", "storageKeys", "bucket") do
        val body = s"(?s)def $what\\(.*?\n\n".r.findFirstIn(world).getOrElse(fail(what))
        assert(body.contains("account."), s"$what does not ask the account")
        assert(!body.contains("status"), s"$what asks what the provider said")
  }

  // ── signing in ────────────────────────────────────────────────────────────

  private var exit: Int                                           = -1
  private def check(directory: String = ".github/workflows"): Int =
    val python = Seq("uv", "run", "--no-project", "--with", "pyyaml", "python")
    Process(python ++ Seq(".github/workflows-check.py", directory), Sources.root.toFile)
      .!(ProcessLogger(_ => ()))

  When("the nightly run signs in to Google Cloud")(() => exit = check())
  Then(
    "it signs in as the identity the repository's variables name, by proving which repository and branch it runs for"
  ) { () =>
    val auth = steps.find(_.path("uses").asText.startsWith("google-github-actions/auth@")).get
    assertEquals(
      auth.path("with").properties.asScala.map(p => p.getKey -> p.getValue.asText).toMap,
      Map(
        "workload_identity_provider" -> "${{ secrets.NIGHTLY_WORKLOAD_IDENTITY_PROVIDER }}",
        "service_account"            -> "${{ secrets.NIGHTLY_WORKFLOW_IDENTITY }}"
      )
    )
    assertEquals(workflow.at("/permissions/id-token").asText, "write")
  }
  Then("the repository holds no Google key, as a file or as a secret of its own") { () =>
    assertEquals(exit, 0)
    // The check itself: a workflow with a key, or a secret, is refused.
    for line <- Vector(
        "credentials_json: x",
        "x: ${{ secrets.GOOGLE_KEY }}",
        // Hidden in the nightly run, where they are needed, and read nowhere else.
        "x: ${{ secrets.NIGHTLY_ACCOUNT }}"
      )
    do
      val directory = Files.createTempDirectory("workflows")
      Files.writeString(directory.resolve("w.yml"), s"on: workflow_dispatch\njobs: {}\n$line\n")
      assertEquals(check(directory.toString), 1, line)
    val tracked =
      Process(Seq("git", "grep", "-lE", "BEGIN (RSA )?PRIVATE KEY"), Sources.root.toFile)
    val holding = tracked.lazyLines_!(ProcessLogger(_ => ())).toVector
    // The suites that look for one name what they look for.
    assertEquals(
      holding.filterNot(_.endsWith("Features.scala")).filterNot(_.endsWith("CloudInstall.scala")),
      Vector.empty
    )
  }

  // ── the sweep ─────────────────────────────────────────────────────────────

  private var chosen: Vector[Vector[String]] = Vector.empty
  Given("something in the test account that no nightly run made") { () =>
    val listings = Sweep.over().listings
    assert(Files.readString(listings.resolve("buckets.json")).contains("billing-export"))
  }
  When("the sweep runs") { () =>
    chosen = Sweep.over().chosen
    assert(chosen.nonEmpty)
  }
  Then("it is still there") { () =>
    for kept <- Vector("billing-export", "somebodys", "ak-by-hand", "provider@", "kept", "bare") do
      assert(
        !chosen.exists(_.exists((name: String) => name.contains(kept))),
        s"$kept would go: $chosen"
      )
  }

  // ── what starts it ────────────────────────────────────────────────────────

  private var event: String = ""
  When("a pull request is opened")(() => event = "pull_request")
  When("a commit is pushed to a branch")(() => event = "push")
  When("the night's schedule comes")(() => event = "schedule")
  When("a maintainer asks for it")(() => event = "workflow_dispatch")
  Then("the nightly run runs")(() => assert(started(event), s"$started"))
  Then("the nightly run does not run")(() => assert(!started(event), s"$started"))
