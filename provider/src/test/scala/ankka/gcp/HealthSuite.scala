package ankka.gcp

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}

class HealthSuite extends munit.FunSuite:
  test("live and ready are asked of the provider each time") {
    var live               = true
    var ready              = false
    val health             = Health(0, () => live, () => ready)
    val http               = HttpClient.newHttpClient()
    def code(path: String) = http
      .send(
        HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${health.boundPort}$path")).build(),
        HttpResponse.BodyHandlers.discarding()
      )
      .statusCode
    try
      assertEquals((code("/live"), code("/ready")), (200, 503))
      ready = true
      live = false
      assertEquals((code("/live"), code("/ready")), (503, 200))
    finally health.close()
  }
