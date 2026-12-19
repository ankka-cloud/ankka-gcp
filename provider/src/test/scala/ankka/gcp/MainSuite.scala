package ankka.gcp

import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

class MainSuite extends munit.FunSuite:

  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(3, "min")

  test("a provider that cannot watch the requests stops, so that something starts it again") {
    val builder = java.lang.ProcessBuilder(
      Paths.get(sys.props("java.home"), "bin", "java").toString,
      "-cp",
      sys.props("java.class.path"),
      "ankka.gcp.Main",
      "0" // any port that is free
    )
    val environment = builder.environment
    environment.asScala.keys.toVector.filter(_.startsWith("KUBE")).foreach(environment.remove)
    environment.remove("GOOGLE_APPLICATION_CREDENTIALS")
    environment.putAll(
      Map(
        "ANKKA_CLOUD_PROVIDER" -> "gcp",
        "ANKKA_CLOUD_ACCOUNT"  -> "acme-test",
        "ANKKA_CLOUD_LOCATION" -> "europe-west2",
        // Nothing listens there.
        "KUBERNETES_MASTER"                 -> "https://127.0.0.1:1",
        "KUBERNETES_AUTH_TRYKUBECONFIG"     -> "false",
        "KUBERNETES_AUTH_TRYSERVICEACCOUNT" -> "false"
      ).asJava
    )
    val process = builder.redirectErrorStream(true).start()
    try
      val output = String(process.getInputStream.readAllBytes())
      assert(process.waitFor(5, TimeUnit.SECONDS), "it went on running")
      assertEquals(process.exitValue, 1, output)
      assert(output.contains("cannot be watched"), output)
    finally process.destroyForcibly(): Unit
  }
