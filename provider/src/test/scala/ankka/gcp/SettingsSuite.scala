package ankka.gcp

import scala.concurrent.duration.*

class SettingsSuite extends munit.FunSuite:

  private val set = Map(
    "ANKKA_CLOUD_PROVIDER" -> "gcp",
    "ANKKA_CLOUD_ACCOUNT"  -> "acme-test",
    "ANKKA_CLOUD_LOCATION" -> "europe-west2"
  )
  private def read(variables: Map[String, String]) = Settings.read(variables.get, "0.1.0")
  private def refused(variables: Map[String, String]): String =
    read(variables).left.getOrElse(fail("the provider would start"))

  test("the three an installation must set, and the defaults of the rest") {
    assertEquals(
      read(set),
      Right(
        Settings("gcp", "acme-test", "europe-west2", None, 1.hour, 5.minutes, "ankka-gcp 0.1.0")
      )
    )
  }

  test("another provider, or none, is refused by name") {
    assertEquals(
      refused(set + ("ANKKA_CLOUD_PROVIDER" -> "none")),
      "ANKKA_CLOUD_PROVIDER is \"none\"; this is the provider for \"gcp\""
    )
    assert(refused(set - "ANKKA_CLOUD_PROVIDER").startsWith("ANKKA_CLOUD_PROVIDER is \"\""))
  }

  test("no account or no location is refused by the variable's name") {
    for name <- Vector("ANKKA_CLOUD_ACCOUNT", "ANKKA_CLOUD_LOCATION") do
      assert(refused(set - name).startsWith(name))
      assert(refused(set + (name -> " ")).startsWith(name))
  }

  test("a duration is written as ankka writes one") {
    def grace(text: String) =
      read(set + ("ANKKA_CLOUD_ROTATION_GRACE" -> text)).map(_.rotationGrace)
    assertEquals(grace("1h"), Right(1.hour))
    assertEquals(grace("2m"), Right(2.minutes))
    assertEquals(grace("30s"), Right(30.seconds))
    assertEquals(grace("45"), Right(45.seconds))
    for name <- Vector("ANKKA_CLOUD_ROTATION_GRACE", "ANKKA_GCP_RETRY_INTERVAL") do
      assert(refused(set + (name -> "PT1H")).startsWith(name))
    assertEquals(
      read(set + ("ANKKA_GCP_RETRY_INTERVAL" -> "10s")).map(_.retryInterval),
      Right(10.seconds)
    )
  }

  test("a key file is refused") {
    assert(
      refused(set + ("GOOGLE_APPLICATION_CREDENTIALS" -> "/key.json")).contains("no key file")
    )
  }
