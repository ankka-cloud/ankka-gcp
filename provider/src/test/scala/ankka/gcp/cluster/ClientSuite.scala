package ankka.gcp.cluster

import ankka.gcp.google.SecretBytes
import com.sun.net.httpserver.{HttpExchange, HttpServer}
import io.fabric8.kubernetes.client.ConfigBuilder

import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

/** The client as the process builds it, against an API server that fails as one does. */
class ClientSuite extends munit.FunSuite:

  test("an offer of a Secret is sent once, whatever becomes of its answer") {
    for answer <- Vector(500, 503, 429, 0) do
      val posts  = AtomicInteger()
      val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
      server.createContext(
        "/",
        (exchange: HttpExchange) =>
          exchange.getRequestBody.readAllBytes()
          // What a second try would meet, had the first been written.
          val code = if posts.incrementAndGet() == 1 then answer else 409
          if code == 0 then exchange.close() // the connection goes, with no answer
          else
            exchange.sendResponseHeaders(code, -1)
            exchange.close()
      ): Unit
      server.start()
      val client = Fabric8Cluster.client(
        new ConfigBuilder()
          .withMasterUrl(s"http://127.0.0.1:${server.getAddress.getPort}")
          .build()
      )
      try
        val error = intercept[ClusterError](
          Fabric8Cluster(client).createSecret("n", "s", Map("a" -> SecretBytes.of("b")))
        )
        assert(!error.refused, s"$answer is read as a refusal")
        assertEquals(posts.get, 1, s"after $answer")
      finally
        client.close()
        server.stop(0)
  }
