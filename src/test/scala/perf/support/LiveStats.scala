package perf.support

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.{AtomicLong, AtomicLongArray}
import java.util.concurrent.{ConcurrentHashMap, Executors, ScheduledExecutorService, TimeUnit}

import scala.jdk.CollectionConverters._

import perf.config.PerfConfig

/** Response-time histogram with 1 ms buckets up to 60 s: exact percentiles, lock-free recording. */
final class Histogram {
  private val MaxMs = 60000
  private val buckets = new AtomicLongArray(MaxMs + 1)
  private val n = new AtomicLong
  private val minMs = new AtomicLong(Long.MaxValue)
  private val maxMs = new AtomicLong(0)

  def record(ms: Long): Unit = {
    val v = math.max(0L, ms)
    buckets.incrementAndGet(math.min(v, MaxMs.toLong).toInt)
    n.incrementAndGet()
    minMs.accumulateAndGet(v, (a, b) => math.min(a, b))
    maxMs.accumulateAndGet(v, (a, b) => math.max(a, b))
  }

  def count: Long = n.get
  def min: Long = if (count == 0) 0 else minMs.get
  def max: Long = maxMs.get

  /** Smallest value such that at least p% of samples are <= it. */
  def percentile(p: Double): Long = {
    val total = count
    if (total == 0) return 0
    val rank = math.max(1L, math.ceil(p / 100.0 * total).toLong)
    var seen = 0L
    var i = 0
    while (i <= MaxMs) {
      seen += buckets.get(i)
      if (seen >= rank) return i
      i += 1
    }
    MaxMs
  }
}

final class RequestStats {
  val times = new Histogram
  val ok = new AtomicLong
  val ko = new AtomicLong
  @volatile var countAtLastTick = 0L
  def total: Long = ok.get + ko.get
}

/**
 * Live numbers for the console:
 *  - users: remaining / active / done (journeys)
 *  - per request: count, OK, KO, req/s over the last interval, min, p95, p99, max
 * Response times come from Api.call (transformResponse); OK/KO comes from SampleAppender (Gatling's own verdict, checks included).
 */
object LiveStats {

  val started = new AtomicLong
  val done = new AtomicLong
  private val requests = new ConcurrentHashMap[String, RequestStats]()
  private val global = new RequestStats

  @volatile private var startMillis = 0L
  @volatile private var endMillis = 0L
  @volatile private var lastTickMillis = 0L
  @volatile private var scheduler: Option[ScheduledExecutorService] = None
  @volatile private var plannedUsers = 0L
  @volatile private var plannedDurationSec = 0

  private def req(name: String) = requests.computeIfAbsent(name, _ => new RequestStats)

  def recordTime(name: String, ms: Long): Unit = { req(name).times.record(ms); global.times.record(ms) }

  def recordStatus(name: String, ok: Boolean): Unit = {
    val (r, g) = (req(name), global)
    if (ok) { r.ok.incrementAndGet(); g.ok.incrementAndGet() } else { r.ko.incrementAndGet(); g.ko.incrementAndGet() }
  }

  def userStarted(): Unit = started.incrementAndGet()
  def userDone(): Unit = done.incrementAndGet()

  // ---------------------------------------------------------------- lifecycle

  def start(plannedUsers: Long, plannedDurationSec: Int): Unit = {
    this.plannedUsers = plannedUsers
    this.plannedDurationSec = plannedDurationSec
    startMillis = System.currentTimeMillis
    lastTickMillis = startMillis
    val s = Executors.newSingleThreadScheduledExecutor { r =>
      val t = new Thread(r, "live-stats"); t.setDaemon(true); t
    }
    val p = PerfConfig.progressSec.toLong
    s.scheduleAtFixedRate(() => safely(println(render(final_ = false))), p, p, TimeUnit.SECONDS)
    scheduler = Some(s)
  }

  def stop(): String = {
    endMillis = System.currentTimeMillis
    scheduler.foreach(_.shutdownNow())
    val text = render(final_ = true)
    println(text)
    text
  }

  private def safely(f: => Unit): Unit = try f catch { case e: Throwable => System.err.println(s"[live-stats] $e") }

  // ---------------------------------------------------------------- rendering

  private val Clock = DateTimeFormatter.ofPattern("HH:mm:ss")

  private def mmss(ms: Long): String = { val s = ms / 1000; f"${s / 60}%02d:${s % 60}%02d" }

  def progressPct: Int = {
    val pct =
      if (plannedDurationSec > 0) (System.currentTimeMillis - startMillis) / 10.0 / plannedDurationSec
      else if (plannedUsers > 0) done.get * 100.0 / plannedUsers
      else 0
    math.min(100, math.max(0, pct.toInt))
  }

  def bar(pct: Int, width: Int = 30): String = {
    val filled = pct * width / 100
    "[" + "=" * filled + "-" * (width - filled) + f"$pct%3d%%]"
  }

  private def sortedRequests: Seq[(String, RequestStats)] = requests.asScala.toSeq.sortBy(_._1)

  def render(final_ : Boolean): String = {
    val now = if (final_) endMillis else System.currentTimeMillis
    val elapsed = now - startMillis
    val window = math.max(1L, now - lastTickMillis) / 1000.0
    val sb = new StringBuilder
    val planned = if (plannedDurationSec > 0) " / " + mmss(plannedDurationSec * 1000L) else ""
    val title = if (final_) "FINAL" else LocalTime.now.format(Clock)
    sb.append(s"\n======== $title | elapsed ${mmss(elapsed)}$planned ").append("=" * 40).append('\n')
    val active = started.get - done.get
    val remaining = math.max(0L, plannedUsers - started.get)
    sb.append(f"${bar(if (final_) 100 else progressPct)}   users: remaining $remaining | active $active | done ${done.get}\n")

    if (!final_) {
      // live snapshot: only OK / KO per request, cumulative since start
      sb.append(f"${"request"}%-28s ${"OK"}%8s ${"KO"}%8s\n")
      sortedRequests.foreach { case (n, r) => sb.append(f"${n.take(28)}%-28s ${r.ok.get}%8d ${r.ko.get}%8d\n") }
      sb.append(f"${"All requests"}%-28s ${global.ok.get}%8d ${global.ko.get}%8d\n")
      lastTickMillis = now
      return sb.toString
    }

    val rateLabel = "avg rps"
    sb.append(f"${"request"}%-28s ${"count"}%8s ${"OK"}%8s ${"KO"}%7s ${"KO%"}%6s ${rateLabel}%8s ${"min"}%6s ${"p95"}%6s ${"p99"}%6s ${"max"}%6s  (ms)\n")
    def line(name: String, r: RequestStats): Unit = {
      val total = r.total
      val rps =
        if (final_) total / math.max(1.0, elapsed / 1000.0)
        else (total - r.countAtLastTick) / window
      if (!final_) r.countAtLastTick = total
      val koPct = if (total == 0) 0.0 else r.ko.get * 100.0 / total
      val t = r.times
      sb.append(f"${name.take(28)}%-28s $total%8d ${r.ok.get}%8d ${r.ko.get}%7d $koPct%5.1f%% $rps%8.1f ${t.min}%6d ${t.percentile(95)}%6d ${t.percentile(99)}%6d ${t.max}%6d\n")
    }
    sortedRequests.foreach { case (n, r) => line(n, r) }
    line("All requests", global)
    if (!final_) lastTickMillis = now
    sb.toString
  }

  // ---------------------------------------------------------------- summary / SLA

  final case class SlaResult(name: String, target: String, actual: String, pass: Boolean)

  def slaResults: Seq[SlaResult] = {
    val g = global
    val errPct = if (g.total == 0) 0.0 else g.ko.get * 100.0 / g.total
    Seq(
      SlaResult("p95 response time", s"<= ${PerfConfig.slaP95Ms} ms", s"${g.times.percentile(95)} ms", g.times.percentile(95) <= PerfConfig.slaP95Ms),
      SlaResult("p99 response time", s"<= ${PerfConfig.slaP99Ms} ms", s"${g.times.percentile(99)} ms", g.times.percentile(99) <= PerfConfig.slaP99Ms),
      SlaResult("error rate", s"< ${PerfConfig.slaErrorPct} %", f"$errPct%.2f %%", errPct < PerfConfig.slaErrorPct)
    )
  }

  def summaryJson: Map[String, Any] = {
    def stats(r: RequestStats) = Map(
      "count" -> r.total, "ok" -> r.ok.get, "ko" -> r.ko.get,
      "minMs" -> r.times.min, "p50Ms" -> r.times.percentile(50), "p90Ms" -> r.times.percentile(90),
      "p95Ms" -> r.times.percentile(95), "p99Ms" -> r.times.percentile(99), "maxMs" -> r.times.max
    )
    val sla = slaResults
    Map(
      "result" -> (if (sla.forall(_.pass)) "PASS" else "FAIL"),
      "durationSec" -> (endMillis - startMillis) / 1000,
      "users" -> Map("started" -> started.get, "done" -> done.get),
      "sla" -> sla.map(s => Map("metric" -> s.name, "target" -> s.target, "actual" -> s.actual, "pass" -> s.pass)),
      "global" -> stats(global),
      "requests" -> sortedRequests.map { case (n, r) => n -> stats(r) }.toMap
    )
  }

  def slaText: String = {
    val sla = slaResults
    val sb = new StringBuilder(s"\nSLA: ${if (sla.forall(_.pass)) "PASS" else "FAIL"}\n")
    sla.foreach(s => sb.append(f"  ${if (s.pass) "PASS" else "FAIL"}%-4s  ${s.name}%-18s target ${s.target}%-12s actual ${s.actual}\n"))
    sb.toString
  }
}
