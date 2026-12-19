package ankka.gcp

import com.sun.net.httpserver.{HttpExchange, HttpServer}

import java.net.InetSocketAddress

/** `/live` while the worker runs, `/ready` once every request there is has been told of. */
final class Health(port: Int, live: () => Boolean, ready: () => Boolean) extends AutoCloseable:

  private val server = HttpServer.create(InetSocketAddress(port), 0)
  answer("/live", live)
  answer("/ready", ready)
  server.start()

  def boundPort: Int = server.getAddress.getPort

  private def answer(path: String, yes: () => Boolean): Unit =
    server.createContext(
      path,
      (exchange: HttpExchange) =>
        exchange.sendResponseHeaders(if yes() then 200 else 503, -1)
        exchange.close()
    ): Unit

  def close(): Unit = server.stop(0)
