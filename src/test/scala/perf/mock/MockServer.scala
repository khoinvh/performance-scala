package perf.mock

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.{Executors, ThreadLocalRandom}

import com.sun.net.httpserver.{HttpExchange, HttpServer}

/**
 * Small fake API for debugging the scripts locally (never load-test a real server from a laptop).
 *
 *   POST /api/login     {"username","password"} -> 200 {"token":...} | 401
 *   GET  /api/products  Bearer token -> 200 {"items":[...]}
 *   POST /api/orders    Bearer token -> 200 {"status":"success","orderId":...}
 *                       ~3% 200 {"status":"error"} (body-level failure), ~1% 503
 *
 * Start: ./mvnw -q test-compile exec:java          (port 8080, or -Dmock.port=9090)
 */
object MockServer {

  private val Password = "Passw0rd!"

  def main(args: Array[String]): Unit = {
    start(sys.props.getOrElse("mock.port", "8080").toInt)
    println("Ctrl+C to stop.")
  }

  /** Starts the mock and returns it; call stop(0) on the result to shut it down. */
  def start(port: Int): HttpServer = {
    val server = HttpServer.create(new InetSocketAddress(port), 512)
    server.setExecutor(Executors.newFixedThreadPool(200))

    server.createContext("/api/login", ex => handle(ex) {
      val body = read(ex)
      sleep(20, 60)
      val user = """"username"\s*:\s*"([^"]+)"""".r.findFirstMatchIn(body).map(_.group(1))
      val ok = body.contains(s""""password":"$Password"""") || body.contains(s""""password": "$Password"""")
      (ex.getRequestMethod, user) match {
        case ("POST", Some(u)) if ok => 200 -> s"""{"token":"tok-$u-${UUID.randomUUID()}"}"""
        case ("POST", _)             => 401 -> """{"error":"invalid credentials"}"""
        case _                       => 405 -> """{"error":"method not allowed"}"""
      }
    })

    server.createContext("/api/products", ex => handle(ex) {
      sleep(30, 120)
      if (!authorized(ex)) 401 -> """{"error":"missing or invalid token"}"""
      else 200 -> (1 to 10).map(i => s"""{"id":$i,"name":"Product $i","price":${i * 10}}""").mkString("""{"items":[""", ",", "]}")
    })

    server.createContext("/api/orders", ex => handle(ex) {
      read(ex)
      sleep(60, 250)
      val dice = ThreadLocalRandom.current.nextInt(100)
      if (!authorized(ex)) 401 -> """{"error":"missing or invalid token"}"""
      else if (dice == 0) 503 -> """{"error":"service unavailable"}"""
      else if (dice <= 3) 200 -> """{"status":"error","message":"out of stock"}"""
      else 200 -> s"""{"status":"success","orderId":"${UUID.randomUUID()}"}"""
    })

    server.start()
    println(s"Mock API on http://localhost:$port  (users user1..user20, password $Password)")
    server
  }

  private def authorized(ex: HttpExchange): Boolean =
    Option(ex.getRequestHeaders.getFirst("Authorization")).exists(_.startsWith("Bearer tok-"))

  private def read(ex: HttpExchange): String = new String(ex.getRequestBody.readAllBytes(), StandardCharsets.UTF_8)

  private def sleep(minMs: Int, maxMs: Int): Unit = Thread.sleep(ThreadLocalRandom.current.nextInt(minMs, maxMs + 1).toLong)

  private def handle(ex: HttpExchange)(f: => (Int, String)): Unit =
    try {
      val (code, body) = f
      val bytes = body.getBytes(StandardCharsets.UTF_8)
      ex.getResponseHeaders.add("Content-Type", "application/json")
      ex.sendResponseHeaders(code, bytes.length.toLong)
      ex.getResponseBody.write(bytes)
    } finally ex.close()
}
