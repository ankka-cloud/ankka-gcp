package ankka.gcp.cluster

import ankka.gcp.contract.*
import ankka.gcp.exec.Executor
import ankka.gcp.fake.{Clock, FakeGoogleCloud}
import ankka.gcp.install.Installed
import ankka.gcp.names.IdentityNames
import ankka.gcp.plan.Requests
import ankka.gcp.plan.Requests.*
import ankka.gcp.{Provider, Sources}
import io.fabric8.kubernetes.api.model.authentication.{TokenRequestBuilder, TokenRequestSpecBuilder}
import io.fabric8.kubernetes.api.model.{
  GenericKubernetesResource,
  NamespaceBuilder,
  ObjectMetaBuilder,
  SecretBuilder
}
import io.fabric8.kubernetes.client.{
  Config,
  KubernetesClient,
  KubernetesClientBuilder,
  KubernetesClientException
}
import org.testcontainers.k3s.K3sContainer
import org.testcontainers.utility.{DockerImageName, MountableFile}

import java.nio.file.Files
import java.time.Duration
import java.util.Base64
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/**
 * The provider in a real cluster, under ankka's own definition and grant and nothing else: what the
 * stand-in for a cluster takes for granted, held to an API server. Google Cloud is the stand-in's.
 */
class ProviderClusterSuite extends munit.FunSuite:

  override def munitIgnore: Boolean         = sys.props.get("ankka.cluster.tests").contains("off")
  override val munitTimeout: FiniteDuration = 5.minutes

  private var k3s: K3sContainer       = null
  private var admin: KubernetesClient = null
  private var own: KubernetesClient   = null
  private var provider: Provider      = null
  private val clock                   = Clock()
  private val google                  = FakeGoogleCloud("acme-test", clock)

  private def config = Config.fromKubeconfig(k3s.getKubeConfigYaml)

  override def beforeAll(): Unit = if !munitIgnore then
    k3s = ProviderClusterSuite.container()
    k3s.start()
    admin = new KubernetesClientBuilder().withConfig(config).build()
    for file <- Vector(
        "cloudresource.yaml",
        "cloud-provider/namespace.yaml",
        "cloud-provider/rbac.yaml"
      )
    do
      admin
        .load(Files.newInputStream(Sources.root.resolve(s"contract/$file")))
        .serverSideApply(): Unit
    admin
      .namespaces()
      .resource(
        new NamespaceBuilder()
          .withMetadata(new ObjectMetaBuilder().withName(namespace).build())
          .build()
      )
      .create(): Unit
    eventually("the definition is served")(requests.inAnyNamespace().list() != null)
    own = ProviderClusterSuite.asProvider(admin, config)
    start()

  override def afterAll(): Unit = if k3s != null then
    if provider != null then provider.stop()
    Vector(own, admin).filter(_ != null).foreach(_.close())
    k3s.stop()

  private def start(): Unit =
    val cluster = Fabric8Cluster(own)
    provider =
      Provider(cluster, Executor(settings, google, cluster, () => clock.now()), () => clock.now())
    provider.start()
    assert(provider.ready)

  private def requests = admin.genericKubernetesResources(CloudRequest.context)

  private def eventually(what: String, within: FiniteDuration = 30.seconds)(
      check: => Boolean
  ): Unit =
    val deadline = within.fromNow
    var passed   = false
    while !passed && deadline.hasTimeLeft() do
      passed =
        try check
        catch case _: KubernetesClientException => false
      if !passed then Thread.sleep(100)
    assert(passed, s"$what did not happen within $within")

  // ── the operator's side ───────────────────────────────────────────────────

  private def write(r: CloudRequest): Unit =
    val resource = new GenericKubernetesResource
    resource.setApiVersion(CloudRequest.ApiVersion)
    resource.setKind(CloudRequest.ResourceKind)
    resource.setMetadata(
      new ObjectMetaBuilder().withNamespace(r.namespace).withName(r.name).build()
    )
    resource.setAdditionalProperty("spec", CloudRequest.write(r.spec))
    requests.inNamespace(r.namespace).resource(resource).serverSideApply(): Unit

  private def now(r: CloudRequest): Option[CloudRequest] =
    Option(requests.inNamespace(r.namespace).withName(r.name).get()).map(CloudRequest.read)

  private def answered(r: CloudRequest): CloudRequest =
    eventually(s"an answer to ${r.ref}")(now(r).exists(_.done))
    now(r).get

  private def ask(r: CloudRequest): CloudRequest =
    write(r)
    answered(r)

  private def delete(r: CloudRequest): Unit =
    requests.inNamespace(r.namespace).withName(r.name).delete(): Unit
    eventually("it is gone")(now(r).isEmpty)

  private def secret(name: String): Map[String, String] =
    admin
      .secrets()
      .inNamespace(namespace)
      .withName(name)
      .get()
      .getData
      .asScala
      .view
      .mapValues(v => String(Base64.getDecoder.decode(v)))
      .toMap

  private val who    = request(Kind.Identity)("serviceAccount" -> "reports")
  private val email  = emailOf(reports)
  private val stored = "reports-cloud-storage"

  // ── in order: each begins where the one before it ended ───────────────────

  test("a service's identity, bucket and storage credential are answered under ankka's grant") {
    val identity = ask(who)
    assertEquals(identity.status.get.phase, Some(Phase.Ready))
    assertEquals(identity.status.get.outputs("identity"), email)
    assertEquals(ask(bucketRequest()).status.get.outputs("bucket"), bucketName)
    val credential = ask(credentialRequest())
    assertEquals(credential.status.get.credentialGeneration, Some(1L))
    val entries = secret(stored)
    assertEquals(entries.keySet, Set("ANKKA_S3_ACCESS_KEY", "ANKKA_S3_SECRET_KEY"))
    assertEquals(
      google.signer(entries("ANKKA_S3_ACCESS_KEY"), entries("ANKKA_S3_SECRET_KEY")),
      Some(IdentityNames.member(email))
    )
    // Made by this provider, and said to be.
    val labels = admin.secrets().inNamespace(namespace).withName(stored).get().getMetadata.getLabels
    assertEquals(labels.asScala.toMap, Map(Cluster.ManagedBy))
  }

  test("a status raises no generation") {
    assertEquals(now(who).map(_.generation), Some(1L))
    assertEquals(now(credentialRequest()).map(_.generation), Some(1L))
  }

  test("the API server refuses the provider a Secret, one it wrote included, and any delete") {
    val secrets   = own.secrets().inNamespace(namespace)
    val forbidden = Vector[() => Any](
      () => secrets.withName(stored).get(),
      () => secrets.list(),
      () => secrets.withName(stored).delete(),
      () =>
        own
          .genericKubernetesResources(CloudRequest.context)
          .inNamespace(namespace)
          .withName(who.name)
          .delete(),
      () =>
        own
          .genericKubernetesResources(CloudRequest.context)
          .inNamespace(namespace)
          .withName(who.name)
          .edit { (r: GenericKubernetesResource) =>
            r.getMetadata.setLabels(java.util.Map.of("a", "b"))
            r
          }
    )
    for attempt <- forbidden do
      assertEquals(intercept[KubernetesClientException](attempt()).getCode, 403)
    assert(now(who).isDefined)
  }

  test("a create that is only tried says whether a Secret is there, and makes none") {
    val cluster = Fabric8Cluster(own)
    assertEquals(cluster.secretThere(namespace, stored), true)
    assertEquals(cluster.secretThere(namespace, "never-made"), false)
    assertEquals(admin.secrets().inNamespace(namespace).withName("never-made").get(), null)
  }

  test("a patch that is only tried changes nothing, and is refused where a patch would be") {
    val cluster = Fabric8Cluster(own)
    val before  = secret(stored)
    cluster.tryPatch(namespace, stored, before.keySet)
    assertEquals(secret(stored), before)
    cluster.tryPatch(namespace, "never-made", before.keySet)

    admin
      .secrets()
      .inNamespace(namespace)
      .resource(
        new SecretBuilder()
          .withMetadata(new ObjectMetaBuilder().withName("sealed").withNamespace(namespace).build())
          .withImmutable(true)
          .withData(java.util.Map.of("A", Base64.getEncoder.encodeToString("kept".getBytes)))
          .build()
      )
      .create(): Unit
    val refusal = intercept[ClusterError](cluster.tryPatch(namespace, "sealed", Set("A")))
    assertEquals(refusal.code, 422)
    assert(refusal.refused)
  }

  test("requests deleted and written again are recovered, and the Secret keeps its credential") {
    val before = secret(stored)
    val keys   = google.keys.size
    Vector(credentialRequest(), bucketRequest(), who).foreach(delete)
    assertEquals(ask(who).status.get.phase, Some(Phase.Recovered))
    assertEquals(ask(bucketRequest()).status.get.phase, Some(Phase.Recovered))
    val credential = ask(credentialRequest())
    assertEquals(credential.status.get.phase, Some(Phase.Ready))
    assertEquals(credential.status.get.credentialReportedAt, None)
    assertEquals(secret(stored), before)
    assertEquals(google.keys.size, keys)
  }

  private val raised = credentialRequest(credential = 2)

  test("a raised credential generation writes over the same Secret, and says when") {
    val before = secret(stored)
    write(raised)
    eventually("the second is in place")(
      now(raised).exists(r => r.done && r.status.get.credentialGeneration.contains(2L))
    )
    assertNotEquals(secret(stored), before)
    assertEquals(
      now(raised).get.status.get.credentialReportedAt,
      google.keys.lastOption.map(_.madeAt)
    )
    assertEquals(google.keys.map(_.active).toVector, Vector(true, true))
  }

  test("a provider that restarts inside the grace still ends the credential before") {
    provider.stop()
    clock.pass(Duration.ofSeconds(3659))
    start()
    Thread.sleep(1000)
    assertEquals(google.keys.map(_.active).toVector, Vector(true, true))
    provider.stop()
    clock.pass(Duration.ofSeconds(1))
    start()
    eventually("the first is ended")(google.keys.map(_.active).toVector == Vector(false, true))
  }

  private def sync(generation: Int) = request(Kind.SecretSync, database)(
    "secretName"      -> "checkout",
    "entries"         -> "A=p_shop_checkout__A,B=p_shop_checkout__B",
    "entryGeneration" -> generation.toString
  )
  private def holding(id: String, value: Option[String]): Unit =
    val made = google.Secret()
    made.versions = Vector(value)
    google.secrets(id) = made

  test("a Secret is made, kept in step, and loses an entry with no value, and only that") {
    holding("p_shop_checkout__A", Some("one"))
    holding("p_shop_checkout__B", Some("two"))
    ask(sync(1))
    assertEquals(secret("checkout"), Map("A" -> "one", "B" -> "two"))
    admin
      .secrets()
      .inNamespace(namespace)
      .resource(
        new SecretBuilder()
          .withMetadata(
            new ObjectMetaBuilder().withName("checkout").withNamespace(namespace).build()
          )
          .withData(java.util.Map.of("C", Base64.getEncoder.encodeToString("another's".getBytes)))
          .build()
      )
      .serverSideApply(): Unit
    holding("p_shop_checkout__A", Some("one again"))
    holding("p_shop_checkout__B", None)
    write(sync(2))
    eventually("the second is kept")(
      now(sync(2)).exists(_.status.exists(_.outputs.get("entryGeneration").contains("2")))
    )
    assertEquals(secret("checkout"), Map("A" -> "one again", "C" -> "another's"))
  }

  test("every other kind is answered under the same grant") {
    google.wrappingKeys(key) = ankka.gcp.plan.Policy("e", Vector.empty)
    val access = request(Kind.SecretAccess)("identity" -> email, "own" -> "s_a_", "read" -> "p_")
    val wrap   = request(Kind.WrappingKey)("identity" -> email, "key" -> key)
    for r <- Vector(access, wrap) do assertEquals(ask(r).status.get.phase, Some(Phase.Ready))
  }

  // ── the image, as installed ───────────────────────────────────────────────

  private val image                      = sys.props("ankka.gcp.image")
  private def docker(args: String*): Int =
    import scala.sys.process.*
    ("docker" +: args).!(ProcessLogger(_ => ()))

  /** The rendered install with settings of the suite's and the image of this build. */
  private def install(cloudProvider: String): Unit =
    def set(variable: String, value: String)(text: String) =
      text.replaceFirst(s"$variable: \".*\"|$variable: none", s"""$variable: "$value"""")
    val text = Vector(
      set("ANKKA_CLOUD_PROVIDER", cloudProvider),
      set("ANKKA_CLOUD_ACCOUNT", "acme-test"),
      set("ANKKA_CLOUD_LOCATION", "europe-west2"),
      (_: String).replace("ankka-gcp:0.0.0", image)
    ).foldLeft(Installed.text)((text, change) => change(text))
    admin
      .load(java.io.ByteArrayInputStream(text.getBytes))
      .forceConflicts()
      .serverSideApply(): Unit

  private def workload =
    admin.apps().deployments().inNamespace("ankka-cloud-provider").withName("ankka-gcp")
  private def pods =
    admin
      .pods()
      .inNamespace("ankka-cloud-provider")
      .withLabel("app.kubernetes.io/name", "ankka-gcp")

  test("the image installed as rendered is ready, and waits on the Google Cloud it cannot reach") {
    if docker("image", "inspect", image) != 0 then
      assert(!sys.env.contains("CI"), s"$image was not built: sbt provider/Docker/publishLocal")
      assume(false, s"$image is not built: sbt provider/Docker/publishLocal")
    provider.stop()
    val saved = Files.createTempFile("image", ".tar")
    assertEquals(docker("save", "-o", saved.toString, image), 0)
    k3s.copyFileToContainer(MountableFile.forHostPath(saved), "/tmp/image.tar")
    val imported = k3s.execInContainer("ctr", "-n", "k8s.io", "images", "import", "/tmp/image.tar")
    assertEquals(imported.getExitCode, 0, imported.getStderr)
    Files.delete(saved)

    install("gcp")
    eventually("the provider is ready", 2.minutes)(
      Option(workload.get()).exists(d => Option(d.getStatus.getReadyReplicas).exists(_ == 1))
    )
    val asked = bucketRequest(subject = Subject("shop", "unanswered"))
    write(asked)
    eventually("it waits", 1.minute)(
      now(asked).flatMap(_.status).flatMap(_.phase).contains(Phase.Waiting)
    )
    val status = now(asked).get.status.get
    assertEquals(status.detail, Some("waiting on Google Cloud, which cannot be reached"))
    assert(status.providerVersion.exists(_.startsWith("ankka-gcp ")))
  }

  test("the image told of another cloud provider stops, and says which setting") {
    assume(docker("image", "inspect", image) == 0, s"$image is not built")
    install("none")
    workload.scale(0)
    eventually("the first is gone", 1.minute)(pods.list().getItems.isEmpty)
    workload.scale(1)
    eventually("it has stopped", 1.minute) {
      val states = pods
        .list()
        .getItems
        .asScala
        .flatMap(_.getStatus.getContainerStatuses.asScala)
        .flatMap(s => Vector(s.getState, s.getLastState))
        .flatMap(s => Option(s).flatMap(x => Option(x.getTerminated)))
      states.exists(_.getExitCode == 1)
    }
    val log = admin
      .pods()
      .inNamespace("ankka-cloud-provider")
      .withName(pods.list().getItems.asScala.head.getMetadata.getName)
      .getLog()
    assert(log.contains("not starting: ANKKA_CLOUD_PROVIDER is \"none\""), log)
  }

object ProviderClusterSuite:
  /** The release ankka's own suites run on, so the two see one API server. */
  val K3s: String = "rancher/k3s:v1.35.1-k3s1"

  /**
   * Testcontainers' own command, and a kubelet that evicts nothing from a machine whose disk is
   * nearly full: its thresholds are shares of the whole disk, and what it does about them reads as
   * a provider that never became ready.
   */
  def container(): K3sContainer =
    val k3s = new K3sContainer(DockerImageName.parse(K3s))
    k3s.setCommand(
      "server",
      "--disable=traefik",
      s"--tls-san=${k3s.getHost}",
      "--kubelet-arg=eviction-hard=nodefs.available<1%,imagefs.available<1%",
      "--kubelet-arg=image-gc-high-threshold=100"
    )
    k3s

  /** A client with the token a pod of the provider's would carry, and so its grant. */
  def asProvider(admin: KubernetesClient, bare: Config): KubernetesClient =
    val token = admin
      .serviceAccounts()
      .inNamespace("ankka-cloud-provider")
      .withName("ankka-cloud-provider")
      .tokenRequest(
        new TokenRequestBuilder()
          .withSpec(new TokenRequestSpecBuilder().withExpirationSeconds(3600L).build())
          .build()
      )
      .getStatus
      .getToken
    bare.setClientCertData(null)
    bare.setClientKeyData(null)
    bare.setOauthToken(token)
    new KubernetesClientBuilder().withConfig(bare).build()
