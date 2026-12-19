package ankka.gcp

import ankka.gcp.cluster.Fabric8Cluster
import ankka.gcp.exec.Executor
import ankka.gcp.google.RestGoogleCloud
import io.fabric8.kubernetes.client.Config
import org.slf4j.LoggerFactory

import java.time.Instant
import scala.util.control.NonFatal

object Main:

  /** Where the Deployment's probes ask. */
  private val Port = 8080

  def main(args: Array[String]): Unit =
    val log = LoggerFactory.getLogger("ankka.gcp.Main")
    Settings.read(sys.env.get, BuildInfo.version) match
      case Left(refusal) =>
        log.error("not starting: {}", refusal)
        sys.exit(1)
      case Right(settings) =>
        val clock    = () => Instant.now()
        val client   = Fabric8Cluster.client(Config.autoConfigure(null))
        val cluster  = Fabric8Cluster(client)
        val executor = Executor(settings, RestGoogleCloud(settings.account), cluster, clock)
        val provider = Provider(cluster, executor, clock)
        val health   =
          Health(args.headOption.fold(Port)(_.toInt), () => provider.alive, () => provider.ready)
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
        // Whatever keeps it from watching, a process that goes on without is one nothing restarts: its
        // health server answers, and no worker ever died. Gone, the Deployment tries again.
        try provider.start()
        catch
          case NonFatal(e) =>
            log.error("stopping: the requests cannot be watched: {}", e.getMessage)
            sys.exit(1)
