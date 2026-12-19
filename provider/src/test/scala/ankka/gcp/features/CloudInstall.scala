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
    val id    = Seq("docker", "create", image).!!.trim
    try
      // Every file of the image, for the two things a Google key is known by.
      val found = (Seq("docker", "export", id) #| Seq(
        "grep",
        "-a",
        "-c",
        "-E",
        "\"type\": *\"service_account\"|-----BEGIN (RSA )?PRIVATE KEY-----"
      )).!!(ProcessLogger(_ => ()))
      fail(s"$image holds something like a key: $found")
    catch case _: RuntimeException => () // grep found nothing, and says so by its exit code
    finally Seq("docker", "rm", id).!(ProcessLogger(_ => ())): Unit

  private def fail(what: String): Nothing = throw AssertionError(what)

  def close(): Unit =
    world.close()
    cluster.close()

object CloudInstall:
  def named(): Option[CloudInstall] = CloudWorld.external.map(CloudInstall(_))
