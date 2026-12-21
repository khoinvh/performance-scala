package perf.support

import scala.concurrent.duration._

import io.gatling.core.Predef._
import io.gatling.core.controller.inject.open.OpenInjectionStep

/**
 * Load shape of one simulation. Each simulation sets its own defaults in code;
 * -D on the command line wins when given (empty = use the code value):
 *
 *   -Dtps=20        journeys per second at full load
 *   -Dtime=600      TOTAL run time in seconds, ramp-up included
 *   -DrampUp=300    seconds to go from 1 to tps (capped at time)
 *
 * Example: tps 20, time 600, rampUp 300 -> 5 min ramp 1 -> 20/s, then 5 min at 20/s.
 * Quick 1-user check: -Dtps=1 -Dtime=1
 */
final case class Load(tps: Double, timeSec: Int, rampUpSec: Int) {
  require(tps > 0, s"tps must be > 0, got $tps")
  require(timeSec > 0, s"time must be > 0 seconds, got $timeSec")

  val rampSec: Int = math.max(0, math.min(rampUpSec, timeSec))
  val holdSec: Int = timeSec - rampSec

  def injection: Seq[OpenInjectionStep] =
    (if (rampSec > 0) Seq(rampUsersPerSec(math.min(1.0, tps)).to(tps).during(rampSec.seconds)) else Nil) ++
      (if (holdSec > 0) Seq(constantUsersPerSec(tps).during(holdSec.seconds)) else Nil)

  /** Journeys expected over the whole run, for "remaining" users. */
  val plannedUsers: Long = math.max(1L, math.round((math.min(1.0, tps) + tps) / 2 * rampSec + tps * holdSec))

  def describe: String = f"tps $tps%.1f | time ${timeSec}s (ramp ${rampSec}s + hold ${holdSec}s) | ~$plannedUsers journeys"

  def asMap: Map[String, Any] =
    Map("tps" -> tps, "timeSec" -> timeSec, "rampUpSec" -> rampSec, "holdSec" -> holdSec, "plannedUsers" -> plannedUsers)
}

object Load {
  private def prop(name: String): Option[String] = sys.props.get(name).map(_.trim).filter(_.nonEmpty)

  /** Code defaults, overridden by -Dtps / -Dtime / -DrampUp when present. */
  def from(tps: Double, timeSec: Int, rampUpSec: Int = 300): Load =
    Load(
      prop("tps").map(_.toDouble).getOrElse(tps),
      prop("time").map(_.toInt).getOrElse(timeSec),
      prop("rampUp").map(_.toInt).getOrElse(rampUpSec)
    )
}
