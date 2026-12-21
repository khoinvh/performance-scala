package perf.support

import io.gatling.core.Predef._
import io.gatling.core.protocol.Protocol
import io.gatling.core.structure.ScenarioBuilder

import perf.config.PerfConfig

/**
 * Base class for every simulation: the load shape comes from the simulation itself.
 *
 *   class MySimulation extends PerfSimulation(baseUrl = "https://staging.example.com", tps = 20, timeSec = 600) {
 *     private val httpProtocol = http.baseUrl(targetUrl)
 *     ...
 *     run(scn, httpProtocol)
 *   }
 *
 * -DbaseUrl / -Dtps / -Dtime / -DrampUp override those defaults when given (empty = code value). Handles run.json, live console stats,
 * summary files and the SLA assertions, so a simulation only describes its requests.
 */
abstract class PerfSimulation(baseUrl: String, tps: Double, timeSec: Int, rampUpSec: Int = 300) extends Simulation {

  /** System under test: the baseUrl given in code, or -DbaseUrl when set. */
  val targetUrl: String = sys.props.get("baseUrl").map(_.trim).filter(_.nonEmpty).getOrElse(baseUrl)

  val load: Load = Load.from(tps, timeSec, rampUpSec)

  before {
    RunContext.write("run.json", Json(PerfConfig.asMap ++ load.asMap ++ Map(
      "baseUrl" -> targetUrl,
      "simulation" -> getClass.getName,
      "startedAt" -> java.time.OffsetDateTime.now.toString,
      "javaVersion" -> sys.props("java.version"),
      "host" -> java.net.InetAddress.getLocalHost.getHostName,
      "gitCommit" -> sys.props.getOrElse("gitCommit", "")
    )))
    println(s"Simulation: ${getClass.getSimpleName} | $targetUrl | ${load.describe}")
    println(s"Run folder: ${RunContext.dir}")
    LiveStats.start(load.plannedUsers, load.timeSec)
  }

  after {
    val table = LiveStats.stop()
    val sla = LiveStats.slaText
    println(sla)
    RunContext.write("summary.txt", table + sla)
    RunContext.write("summary.json", Json(LiveStats.summaryJson))
    println(s"Samples and summary: ${RunContext.dir}")
  }

  /** Call once at the end of the simulation body. */
  protected def run(scn: ScenarioBuilder, protocols: Protocol*): Unit =
    setUp(scn.inject(load.injection))
      .protocols(protocols: _*)
      .assertions( // Gatling's own verdict: fails the Maven build (exit code != 0) when the SLA is missed
        global.responseTime.percentile(95).lte(PerfConfig.slaP95Ms),
        global.responseTime.percentile(99).lte(PerfConfig.slaP99Ms),
        global.failedRequests.percent.lt(PerfConfig.slaErrorPct)
      )
}
