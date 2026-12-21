package perf.simulations

import scala.concurrent.duration._

import io.gatling.core.Predef._
import io.gatling.http.Predef._

import perf.support.Api.{journey, timed}
import perf.support.PerfSimulation

/**
 * User journey: login -> list products -> place order.
 *
 * A request is KO when the status is not 200 OR the body says it failed (e.g. 200 with {"status":"error"}).
 *
 * Defaults below, override with -D:
 *   baseUrl http://localhost:8080 (local mock)
 *   tps 60 journeys/s, time 900 s total = ramp 300 s + hold 600 s
 *
 *   ./run.sh CheckoutSimulation -Dtps=1 -Dtime=1       1 user (mock: ./mvnw -q test-compile exec:java)
 *   ./run.sh CheckoutSimulation -Dtps=20 -Dtime=600    20/s for 10 min
 *   ./run.sh CheckoutSimulation -DbaseUrl=https://...  another environment
 */
class CheckoutSimulation extends PerfSimulation(
  baseUrl = "http://localhost:8080",
  tps = 60,
  timeSec = 900,
  rampUpSec = 300
) {

  private val httpProtocol = http
    .baseUrl(targetUrl)
    .acceptHeader("application/json")
    .contentTypeHeader("application/json")
    .userAgentHeader("gatling-perf")
    .shareConnections // service-to-service style; remove to give each virtual user its own connections like browsers

  private val users = csv("data/users.csv").circular

  private val login = timed("POST /api/login") {
    http("POST /api/login")
      .post("/api/login")
      .body(StringBody("""{"username":"#{username}","password":"#{password}"}"""))
      .check(status.is(200))
      .check(jsonPath("$.token").saveAs("token"))
  }

  private val products = timed("GET /api/products") {
    http("GET /api/products")
      .get("/api/products")
      .header("Authorization", "Bearer #{token}")
      .check(status.is(200))
      .check(jsonPath("$.items[*].id").findRandom.saveAs("productId"))
  }

  private val order = timed("POST /api/orders") {
    http("POST /api/orders")
      .post("/api/orders")
      .header("Authorization", "Bearer #{token}")
      .body(ElFileBody("bodies/order.json"))
      .check(status.is(200))
      .check(jsonPath("$.status").is("success")) // 200 + {"status":"error"} is a KO
      .check(jsonPath("$.orderId").saveAs("orderId"))
  }

  private val scn = scenario("Checkout").exec(
    journey(
      feed(users)
        .exec(login)
        .pause(1.second, 2.seconds) // think time
        .exec(products)
        .pause(1.second, 3.seconds)
        .exec(order)
    )
  )

  run(scn, httpProtocol)
}
