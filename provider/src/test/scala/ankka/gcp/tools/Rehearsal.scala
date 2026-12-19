package ankka.gcp.tools

import ankka.gcp.cluster.{Fabric8Cluster, ProviderClusterSuite}
import ankka.gcp.exec.Executor
import ankka.gcp.fake.{FakeGoogleCloud, RealClock}
import ankka.gcp.{Provider, Settings, Sources}
import io.fabric8.kubernetes.client.{Config, KubernetesClientBuilder}
import org.testcontainers.k3s.K3sContainer
import org.testcontainers.utility.DockerImageName

import java.nio.file.{Files, Path, Paths}
import scala.sys.process.*

/**
 * The nightly run without a cloud: a k3s cluster prepared by the nightly's own script, and this
 * provider answering in it over the stand-in for Google Cloud, for ankka's suite to be run against
 * in its external mode. Runs until it is stopped.
 *
 * {{{
 * ANKKA_CHECKOUT=<ankka at the release> sbt 'provider/Test/runMain ankka.gcp.tools.Rehearsal k3s.yaml'
 *
 * # then, in that checkout:
 * ANKKA_CLOUD_PROVIDER=gcp ANKKA_CLOUD_ACCOUNT=acme-test ANKKA_CLOUD_LOCATION=europe-west2 \
 *   ANKKA_CLOUD_ROTATION_GRACE=20s \
 *   sbt -Dankka.cloud.external=<k3s.yaml> 'controlPlane/testOnly *CloudProviderClusterFeatures'
 * }}}
 */
object Rehearsal:

  def main(args: Array[String]): Unit =
    val kubeconfig: Path = Paths.get(args.head).toAbsolutePath
    val k3s              = new K3sContainer(DockerImageName.parse(ProviderClusterSuite.K3s))
    // Testcontainers' own command, and a kubelet that evicts nothing from a laptop whose disk is
    // nearly full: what it evicts first is the authority every service's certificate comes from.
    k3s.setCommand(
      "server",
      "--disable=traefik",
      s"--tls-san=${k3s.getHost}",
      "--kubelet-arg=eviction-hard=nodefs.available<1%,imagefs.available<1%",
      "--kubelet-arg=image-gc-high-threshold=100"
    )
    k3s.start()
    Files.writeString(kubeconfig, k3s.getKubeConfigYaml)
    def run(command: String*): Unit =
      val code = Process(
        command,
        Sources.root.toFile,
        "KUBECONFIG" -> kubeconfig.toString
      ).!
      if code != 0 then throw IllegalStateException(s"${command.mkString(" ")} ended with $code")
    run("scripts/nightly/platform.sh")
    for file <- Vector("namespace", "rbac") do
      run("kubectl", "apply", "--server-side", "-f", s"contract/cloud-provider/$file.yaml")

    val client = new KubernetesClientBuilder()
      .withConfig(Config.fromKubeconfig(k3s.getKubeConfigYaml))
      .build()
    val own = ProviderClusterSuite.asProvider(client, Config.fromKubeconfig(k3s.getKubeConfigYaml))
    val settings = Settings
      .read(
        Map(
          "ANKKA_CLOUD_PROVIDER"       -> "gcp",
          "ANKKA_CLOUD_ACCOUNT"        -> "acme-test",
          "ANKKA_CLOUD_LOCATION"       -> "europe-west2",
          "ANKKA_CLOUD_ROTATION_GRACE" -> "20s"
        ).get,
        "rehearsal"
      )
      .fold(reason => throw IllegalStateException(reason), identity)
    val cluster = Fabric8Cluster(own)
    val google  = FakeGoogleCloud(settings.account, RealClock)
    Provider(
      cluster,
      Executor(settings, google, cluster, () => RealClock.now()),
      () => RealClock.now()
    ).start()
    println(s"rehearsing: $kubeconfig")
    Thread.currentThread.join()
