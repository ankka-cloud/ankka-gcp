package ankka.gcp.features

import ankka.gcp.contract.*
import ankka.gcp.google.Call
import ankka.gcp.install.{Installed, Readme}
import ankka.gcp.names.{BucketNames, IdentityNames}
import ankka.testkit.GherkinSuite

import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

/** `features/install/`: the install as it is rendered, and the process as it starts. */
class InstallFeatures extends GherkinSuite("../features/install"):

  private lazy val external: Option[CloudInstall] = CloudInstall.named()

  // Asked for while the suite is being built, before any field of it is set.
  private def reaches =
    "the cloud provider reaches Google Cloud as its workload identity and holds no Google key"

  override protected def ranOutside: Map[String, String] =
    val release =
      "the release workflow, on a version tag; .github/workflows-check.py holds its trigger"
    Map(
      "a version tag publishes one image of the cloud provider, and nothing else publishes one" ->
        release,
      "nothing but a version tag publishes an image" -> release
    ) ++ Option.when(CloudWorld.external.isEmpty)(
      reaches -> "the nightly run, step 9, with -Dankka.gcp.external"
    )

  override def afterAll(): Unit = external.foreach(_.close())

  // ── in a real cluster and account ─────────────────────────────────────────

  private def install: CloudInstall = external.getOrElse(fail("needs -Dankka.gcp.external"))

  Given("an installation with the cloud provider installed as the README says") { () =>
    install.waitUntilReady()
  }
  When("the cloud provider fulfils a cloud request")(() => install.fulfilOne())
  Then("it reached Google Cloud as its workload identity")(() => install.assertPrincipal())
  Then("neither the install, the image nor the running workload holds a Google key") { () =>
    install.assertNoKey()
  }

  // ── starting ──────────────────────────────────────────────────────────────

  private var variables: Map[String, String] = Map.empty
  private var exit: Int                      = 0
  private var output: String                 = ""
  private var wrong: String                  = ""

  private val right = Map(
    "ANKKA_CLOUD_PROVIDER" -> "gcp",
    "ANKKA_CLOUD_ACCOUNT"  -> "acme-test",
    "ANKKA_CLOUD_LOCATION" -> "europe-west2"
  )
  private def wronged(variable: String, value: String): Unit =
    wrong = variable
    variables = right + (variable -> value)

  Given("settings that name the cloud provider {string}")(
    wronged("ANKKA_CLOUD_PROVIDER", _: String)
  )
  Given("settings that name no cloud account")(() => wronged("ANKKA_CLOUD_ACCOUNT", ""))
  Given("settings that name no location")(() => wronged("ANKKA_CLOUD_LOCATION", ""))
  When("the cloud provider starts") { () =>
    val jvm     = java.nio.file.Paths.get(sys.props("java.home"), "bin", "java").toString
    val builder =
      ProcessBuilder(jvm, "-cp", sys.props("java.class.path"), "ankka.gcp.Main")
        .redirectErrorStream(true)
    // Not the suite's own: the nightly run is signed in to Google Cloud, and the provider refuses to
    // start with what that sets before it looks at anything else.
    builder.environment.remove("GOOGLE_APPLICATION_CREDENTIALS")
    builder.environment.putAll(variables.asJava)
    val process = builder.start()
    output = String(process.getInputStream.readAllBytes())
    assert(process.waitFor(60, TimeUnit.SECONDS), "it went on running")
    exit = process.exitValue
  }
  Then("the cloud provider stops and says which setting is wrong") { () =>
    assertEquals(exit, 1, output)
    assert(output.contains(s"not starting: $wrong"), output)
  }
  Then("no cloud request is fulfilled")(() => assert(!output.contains("retry interval"), output))

  // ── what is applied ───────────────────────────────────────────────────────

  Given("the platform's cloud provider component")(() => assertEquals(Installed.vendored.size, 5))
  When("an administrator applies the install") { () =>
    if !sys.env.contains("CI") then assume(Installed.available, "kubectl is not installed")
    assert(Installed.rendered.nonEmpty)
  }
  private def rendered(kind: String) = Installed.rendered.find(Installed.kind(_) == kind).get
  Then(
    "the namespace of the cloud provider holds the cloud provider's workload, reading the component's settings"
  ) { () =>
    val deployment = rendered("Deployment")
    assertEquals(
      deployment.at("/metadata/namespace").asText,
      rendered("Namespace").at("/metadata/name").asText
    )
    assertEquals(
      deployment.at("/spec/template/spec/containers/0/envFrom/0/configMapRef/name").asText,
      rendered("ConfigMap").at("/metadata/name").asText
    )
  }
  Then("the identity of the cloud provider in the cluster is bound to its Google identity") { () =>
    val bound = rendered("ServiceAccount").at("/metadata/annotations")
    assert(bound.has("iam.gke.io/gcp-service-account"))
  }
  Then("the grant of the cloud provider in the cluster is the component's, unchanged") { () =>
    for kind <- Vector("ClusterRole", "ClusterRoleBinding") do
      assertEquals(Some(rendered(kind)), Installed.vendored.find(Installed.kind(_) == kind))
  }

  // ── the README's roles ────────────────────────────────────────────────────

  private val world = OfflineWorld()

  Given("a Google identity with the roles the README lists and no other") { () =>
    world.begin()
    world.google.lacking = Call.values.flatMap(_.permissions).toSet -- Readme.granted
  }
  private var answered: Vector[Status] = Vector.empty
  When("the cloud provider, acting as it, fulfils a cloud request of each of the six kinds") { () =>
    val subject = Subject("shop", "reports")
    val email   = IdentityNames.emailOf(subject, world.settings.account)
    val bucket  = BucketNames.service("acme", "shop", "reports")
    world.putSecretValue("p_shop_checkout__A", "a")
    val requests = Vector[(Kind, Map[String, String])](
      Kind.Identity -> Map("serviceAccount" -> "reports"),
      // Encrypted, public and changed afterwards, so every call a bucket can need is made.
      Kind.Bucket -> Map(
        "purpose"        -> "service",
        "softDeleteDays" -> "7",
        "namePrefix"     -> "acme",
        "public"         -> "true",
        "kmsKey"         -> world.wrappingKey
      ),
      Kind.BucketCredential -> Map(
        "bucket"     -> bucket,
        "identity"   -> email,
        "secretName" -> "s"
      ),
      Kind.SecretAccess -> Map("identity" -> email, "own" -> "s_a_", "read" -> "p_"),
      Kind.SecretSync   -> Map(
        "secretName"      -> "checkout",
        "entries"         -> "A=p_shop_checkout__A",
        "entryGeneration" -> "1"
      ),
      Kind.WrappingKey -> Map("identity" -> email, "key" -> world.wrappingKey)
    )
    assertEquals(requests.map(_._1).toSet, Kind.known.toSet)
    def ref(kind: Kind) = Ref("ankka-shop", kind.text)
    for (kind, parameters) <- requests do
      world.write(ref(kind), Spec("gcp", kind, subject, 0, parameters))
    answered = requests.map((kind, _) => world.request(ref(kind)).get.status.get)

    val asked = requests.toMap
    world.write(
      ref(Kind.Bucket),
      Spec("gcp", Kind.Bucket, subject, 0, asked(Kind.Bucket) + ("softDeleteDays" -> "30"))
    )
    world.write(
      ref(Kind.BucketCredential),
      Spec("gcp", Kind.BucketCredential, subject, 2, asked(Kind.BucketCredential))
    )
    world.grace(ref(Kind.BucketCredential))
    answered ++= requests.map((kind, _) => world.request(ref(kind)).get.status.get)
  }
  Then("each fulfilment says {string}") { (phase: String) =>
    assertEquals(answered.map(_.phase).distinct, Vector(Some(Phase.valueOf(phase))), s"$answered")
  }
  Then("every permission the cloud provider used is in a role the README lists") { () =>
    val calls = world.google.calls.map(_._1).toSet
    assertEquals(Call.values.toSet -- calls, Set.empty[Call])
    assertEquals(calls.flatMap(_.permissions) -- Readme.granted, Set.empty[String])
    world.end()
  }
