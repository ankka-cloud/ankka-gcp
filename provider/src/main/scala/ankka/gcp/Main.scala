package ankka.gcp

import ankka.gcp.cluster.Fabric8Cluster
import ankka.gcp.exec.Executor
import ankka.gcp.google.RestGoogleCloud
import io.fabric8.kubernetes.client.KubernetesClientBuilder
import org.slf4j.LoggerFactory

import java.time.Instant

object Main:

  private val Port = 8080

  def main(args: Array[String]): Unit =
    val log = LoggerFactory.getLogger("ankka.gcp.Main")
    Settings.read(sys.env.get, BuildInfo.version) match
      case Left(refusal) =>
        log.error("not starting: {}", refusal)
        sys.exit(1)
      case Right(settings) =>
        val clock    = () => Instant.now()
        val client   = new KubernetesClientBuilder().build()
        val cluster  = Fabric8Cluster(client)
        val executor = Executor(settings, RestGoogleCloud(settings.account), cluster, clock)
        val provider = Provider(cluster, executor, clock)
        val health   = Health(Port, () => provider.alive, () => provider.ready)
        Runtime.getRuntime.addShutdownHook(Thread(() =>
          provider.stop()
          client.close()
          health.close()
        ))
        log.info(
          "{} for ankka {}: account {}, location {}, wrapping key {}, rotation grace {}, retry interval {}",
          settings.version,
          BuildInfo.ankka,
          settings.account,
          settings.location,
          settings.kmsKey.getOrElse("none"),
          settings.rotationGrace,
          settings.retryInterval
        )
        provider.start()
