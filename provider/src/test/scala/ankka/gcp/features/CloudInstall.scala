package ankka.gcp.features

import ankka.gcp.contract.*
import ankka.gcp.names.IdentityNames

import java.time.Instant
import scala.jdk.CollectionConverters.*
import scala.sys.process.*

/**
 * The provider as installed in the cluster a suite is given, and what Google Cloud logged of it.
 */
final class CloudInstall(kubeconfig: String) extends AutoCloseable:

  private val cluster = CloudCluster(kubeconfig)
  private val account = CloudAccount(cluster.settings.account)
  private val world   = CloudWorld(kubeconfig)
  private val since   = Instant.now()
  private val subject = Subject(s"install-${since.getEpochSecond}", "reports")

  def waitUntilReady(): Unit = cluster.waitUntilReady()

  def fulfilOne(): Unit =
    val ref = Ref(s"ankka-${subject.project}", "reports-identity")
    world.write(ref, Spec("gcp", Kind.Identity, subject, 0, Map("serviceAccount" -> "reports")))
    world.settle(ref)
    assert(world.request(ref).exists(_.done), s"${world.request(ref)}")

  /**
   * The call that made the account, under the identity the cluster's ServiceAccount is bound to.
   */
  def assertPrincipal(): Unit =
    val made = IdentityNames.id(subject)
    world.eventually("the provider's call is logged", World.ChangedPolicy)(
      account
        .callsOf(CloudWorld.providerIdentity, since)
        .exists(_.toString.contains(made))
    )

  def assertNoKey(): Unit =
    val pod = cluster.pods.list().getItems.asScala.head
    for volume <- pod.getSpec.getVolumes.asScala do
      assert(volume.getSecret == null && volume.getConfigMap == null, s"mounts ${volume.getName}")
    val container = pod.getSpec.getContainers.asScala.head
    for variable <- container.getEnv.asScala do
      assert(variable.getName != "GOOGLE_APPLICATION_CREDENTIALS")
      assert(Option(variable.getValueFrom).forall(_.getSecretKeyRef == null))
    val image = container.getImage
    val id    = Seq("docker", "create", "--platform", "linux/amd64", image).!!.trim
    try
      val files = java.lang.ProcessBuilder("docker", "export", id).start()
      try assert(!KeyScan.holdsKey(files.getInputStream), s"$image holds a Google key")
      finally files.destroy()
    finally Seq("docker", "rm", id).!(ProcessLogger(_ => ())): Unit

  def close(): Unit =
    world.close()
    cluster.close()

object CloudInstall:
  def named(): Option[CloudInstall] = CloudWorld.external.map(CloudInstall(_))

/** Looks through bytes for a service account's key: its file's own mark, or the key itself. */
object KeyScan:

  // A header alone is not a key: every library that reads one carries the text.
  private val Key =
    """"type"\s*:\s*"service_account"|-----BEGIN (RSA )?PRIVATE KEY-----(\\n|\s)+[A-Za-z0-9+/]{40}""".r

  private val Window  = 1 << 22
  private val Overlap = 1 << 10

  def holdsKey(bytes: java.io.InputStream): Boolean =
    @annotation.tailrec
    def look(before: String): Boolean =
      val next = bytes.readNBytes(Window)
      if next.isEmpty then false
      else
        val text = before + String(next, java.nio.charset.StandardCharsets.ISO_8859_1)
        if Key.findFirstIn(text).isDefined then true else look(text.takeRight(Overlap))
    look("")
