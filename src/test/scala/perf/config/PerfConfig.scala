package perf.config

/**
 * Settings shared by all simulations, from -D system properties or env vars.
 * baseUrl and the load shape (tps / time / rampUp) are NOT here: each simulation sets them, see PerfSimulation.
 *
 *   slaP95Ms / slaP99Ms / slaErrorPct    acceptance criteria, checked by Gatling assertions
 *   koSamplesPerError   how many KO samples to keep per request name + error message
 *   progressSec    console progress interval
 *   maskKeys       header / JSON / session keys whose values are replaced by *** in saved samples
 */
object PerfConfig {

  private def prop(name: String, default: String): String =
    sys.props.get(name).orElse(sys.env.get(toEnv(name))).filter(_.nonEmpty).getOrElse(default)

  // slaErrorPct -> SLA_ERROR_PCT, koSamplesPerError -> KO_SAMPLES_PER_ERROR
  private def toEnv(name: String): String = name.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase

  private def int(name: String, default: Int): Int = prop(name, default.toString).toInt
  private def dbl(name: String, default: Double): Double = prop(name, default.toString).toDouble

  val slaP95Ms: Int = int("slaP95Ms", 800)
  val slaP99Ms: Int = int("slaP99Ms", 1500)
  val slaErrorPct: Double = dbl("slaErrorPct", 1.0)

  val koSamplesPerError: Int = int("koSamplesPerError", 3)
  val progressSec: Int = int("progressSec", 5)

  val maskKeys: Seq[String] =
    prop("maskKeys", "authorization,cookie,set-cookie,x-api-key,password,token,accessToken,refreshToken")
      .split(",").map(_.trim).filter(_.nonEmpty).toSeq

  def asMap: Map[String, Any] = Map(
    "slaP95Ms" -> slaP95Ms, "slaP99Ms" -> slaP99Ms, "slaErrorPct" -> slaErrorPct,
    "koSamplesPerError" -> koSamplesPerError, "progressSec" -> progressSec
  )
}
