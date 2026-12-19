package ankka.gcp.cluster

import ankka.gcp.contract.{CloudRequest, Ref, Status}
import ankka.gcp.google.SecretBytes
import io.fabric8.kubernetes.api.model.{
  GenericKubernetesResource,
  ObjectMetaBuilder,
  Secret,
  SecretBuilder
}
import io.fabric8.kubernetes.client.dsl.base.{PatchContext, PatchType}
import io.fabric8.kubernetes.client.informers.ResourceEventHandler
import io.fabric8.kubernetes.client.{
  Config,
  KubernetesClient,
  KubernetesClientBuilder,
  KubernetesClientException
}

import java.util.Base64
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

/** The cluster through fabric8, under whatever grant the client carries. */
final class Fabric8Cluster(client: KubernetesClient) extends Cluster:
  import Cluster.*

  private def resources = client.genericKubernetesResources(CloudRequest.context)

  def request(ref: Ref): Option[CloudRequest] =
    asking(s"reading $ref") {
      Option(resources.inNamespace(ref.namespace).withName(ref.name).get()).map(CloudRequest.read)
    }

  def requests(): Vector[CloudRequest] =
    asking("listing requests") {
      resources.inAnyNamespace().list().getItems.asScala.map(CloudRequest.read).toVector
    }

  def writeStatus(ref: Ref, status: Status): Unit =
    asking(s"writing the status of $ref") {
      try
        resources
          .inNamespace(ref.namespace)
          .withName(ref.name)
          .editStatus { (current: GenericKubernetesResource) =>
            current.setAdditionalProperty("status", CloudRequest.write(status))
            current
          }: Unit
      catch case e: KubernetesClientException if e.getCode == 404 => ()
    }

  def secretThere(namespace: String, name: String): Boolean =
    create(namespace, name, Map.empty, dryRun = true) == Created.Exists

  def createSecret(namespace: String, name: String, entries: Map[String, SecretBytes]): Created =
    create(namespace, name, entries, dryRun = false)

  private def create(
      namespace: String,
      name: String,
      entries: Map[String, SecretBytes],
      dryRun: Boolean
  ): Created =
    asking(s"offering the Secret $namespace/$name") {
      val (label, value) = ManagedBy
      val metadata       = new ObjectMetaBuilder()
        .withNamespace(namespace)
        .withName(name)
        .withLabels(java.util.Map.of(label, value))
        .build()
      val secret: Secret = new SecretBuilder()
        .withMetadata(metadata)
        .withType("Opaque")
        .withData(entries.view.mapValues(encoded).toMap.asJava)
        .build()
      val offered = client.secrets().inNamespace(namespace).resource(secret)
      try
        if dryRun then offered.dryRun().create(): Unit else offered.create(): Unit
        Created.Created
      catch case e: KubernetesClientException if e.getCode == 409 => Created.Exists
    }

  def patchSecret(
      namespace: String,
      name: String,
      entries: Map[String, Option[SecretBytes]]
  ): Patched = patch(namespace, name, entries, dryRun = false)

  def tryPatch(namespace: String, name: String, entries: Set[String]): Patched =
    // A value the Secret does not hold, or nothing would change and nothing would be refused.
    val value = SecretBytes.of(java.util.UUID.randomUUID().toString)
    patch(namespace, name, entries.map(_ -> Some(value)).toMap, dryRun = true)

  private def patch(
      namespace: String,
      name: String,
      entries: Map[String, Option[SecretBytes]],
      dryRun: Boolean
  ): Patched =
    asking(s"patching the Secret $namespace/$name") {
      // `data`, not `stringData`: a null there takes an entry out, and here it would do nothing.
      val data = java.util.HashMap[String, String]()
      entries.foreach((entry, value) => data.put(entry, value.fold(null)(encoded)))
      val secret = client.secrets().inNamespace(namespace).withName(name)
      // With an object, which is sent as it is. With a text, fabric8 reads the Secret first, and the
      // grant has no such verb.
      val context = PatchContext.of(PatchType.JSON_MERGE)
      val body    = new SecretBuilder().withData(data).build()
      try
        if dryRun then secret.dryRun().patch(context, body): Unit
        else secret.patch(context, body): Unit
        Patched.Patched
      catch case e: KubernetesClientException if e.getCode == 404 => Patched.Absent
    }

  def watch(changed: Ref => Unit): Watch =
    def refOf(r: GenericKubernetesResource) = Ref(r.getMetadata.getNamespace, r.getMetadata.getName)
    val handler                             = new ResourceEventHandler[GenericKubernetesResource]:
      def onAdd(r: GenericKubernetesResource): Unit = changed(refOf(r))

      /** What raises no generation is a status, and those are this provider's own. */
      def onUpdate(old: GenericKubernetesResource, now: GenericKubernetesResource): Unit =
        if old.getMetadata.getGeneration != now.getMetadata.getGeneration ||
          old.getMetadata.getUid != now.getMetadata.getUid
        then changed(refOf(now))

      /** A request that goes is nothing to do: the provider deletes nothing. */
      def onDelete(r: GenericKubernetesResource, unknown: Boolean): Unit = ()
    val informer = resources.inAnyNamespace().runnableInformer(0L)
    informer.addEventHandler(handler)
    informer.start().toCompletableFuture.get(60, TimeUnit.SECONDS): Unit
    new Watch:
      def running: Boolean = informer.isRunning
      def close(): Unit    = informer.close()

  private def encoded(value: SecretBytes): String = Base64.getEncoder.encodeToString(value.bytes)

  /** The API server's own words may quote what was sent, so only its code goes any further. */
  private def asking[A](what: String)(call: => A): A =
    try call
    catch case e: KubernetesClientException => throw ClusterError(what, e.getCode)

object Fabric8Cluster:
  /**
   * The client the process uses, which sends nothing twice. fabric8 would try again ten times by
   * itself, a `POST` too, and the conflict of a second try with a first that was written but not
   * answered reads as a Secret that was already there. What is tried again is this provider's to
   * say.
   */
  def client(config: Config): KubernetesClient =
    config.setRequestRetryBackoffLimit(0)
    new KubernetesClientBuilder().withConfig(config).build()
