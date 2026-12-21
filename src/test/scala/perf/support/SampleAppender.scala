package perf.support

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.{Instant, ZoneId}
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.{ConcurrentHashMap, ExecutorService, Executors, TimeUnit}

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase

import perf.config.PerfConfig

/**
 * Receives Gatling's full request/response dump (logger io.gatling.http.engine.response at TRACE, see logback-test.xml)
 * for EVERY request, and:
 *   1. counts OK / KO per request name for the live console (LiveStats)
 *   2. saves samples, many virtual users write at the same time, so "first one wins" uses ConcurrentHashMap:
 *        OK/<request>.txt                       first OK response per request name
 *        KO/<request>__<error>__<n>.txt         first N KO per request name + error message
 *   3. masks secrets (tokens, passwords, cookies) before writing
 * Files are written on a background thread so the load generator is never slowed down by disk I/O.
 */
class SampleAppender extends AppenderBase[ILoggingEvent] {

  private val Sep = "========================="
  private val MaxKoFilesPerRequest = 50

  private val okSaved = ConcurrentHashMap.newKeySet[String]()
  private val koPerError = new ConcurrentHashMap[String, AtomicInteger]()
  private val koPerRequest = new ConcurrentHashMap[String, AtomicInteger]()
  private var writer: ExecutorService = _

  private val TimeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault)
  private val StatusLine = """(?s)^(.*): (OK|KO) ?(.*)$""".r

  override def start(): Unit = {
    writer = Executors.newSingleThreadExecutor { r =>
      val t = new Thread(r, "sample-writer"); t.setDaemon(true); t
    }
    super.start()
  }

  override def stop(): Unit = {
    if (writer != null) { writer.shutdown(); writer.awaitTermination(10, TimeUnit.SECONDS) }
    super.stop()
  }

  override def append(e: ILoggingEvent): Unit = {
    val msg = e.getFormattedMessage
    if (msg == null || !msg.contains("HTTP request:")) return // the short "Request 'x' failed" debug line

    val sections = msg.split(Sep).map(_.trim)
    // [0] ">>>>\nRequest:\n<name>: OK|KO <error>"  [1] "Session:\n..."  [2] "HTTP request:\n..."  [3] "HTTP response:\n...<<<<"
    val statusLine = sections.headOption.map(_.linesIterator.dropWhile(_ != "Request:").drop(1).mkString("\n")).getOrElse("")
    statusLine match {
      case StatusLine(name, status, error) =>
        val ok = status == "OK"
        LiveStats.recordStatus(name, ok)
        if (ok) { if (okSaved.add(name)) save(name, status, "", sections, e.getTimeStamp, Some(RunContext.okDir.resolve(safe(name) + ".txt"))) }
        else saveKo(name, error.trim, sections, e.getTimeStamp)
      case _ => // unknown format: ignore rather than break the run
    }
  }

  private def saveKo(name: String, error: String, sections: Array[String], ts: Long): Unit = {
    val n = koPerError.computeIfAbsent(name + "|" + error, _ => new AtomicInteger).incrementAndGet()
    if (n > PerfConfig.koSamplesPerError) return
    if (koPerRequest.computeIfAbsent(name, _ => new AtomicInteger).incrementAndGet() > MaxKoFilesPerRequest) return
    val file = RunContext.koDir.resolve(s"${safe(name)}__${safe(error).take(60)}__$n.txt")
    save(name, "KO", error, sections, ts, Some(file))
  }

  private def save(name: String, status: String, error: String, sections: Array[String], ts: Long,
                   target: Option[java.nio.file.Path]): Unit = {
    def section(prefix: String): String =
      sections.find(_.startsWith(prefix)).map(_.stripPrefix(prefix).replace("<<<<<<<<<<<<<<<<<<<<<<<<<", "").trim).getOrElse("(none)")

    // "body:StringChunksRequestBody{charset=UTF-8, content={...}}" -> "body:\n{...}"
    def cleanRequest(s: String): String =
      s.replaceAll("(?s)body:\\w+RequestBody\\{charset=[^,]+, content=(.*)\\}\\s*$", "body:\n$1")

    // Session(Checkout,1,HashMap(k -> v, ...),OK,...) -> one "k = v" per line, Gatling internals dropped
    def cleanSession(s: String): String = {
      val Attrs = """(?s)Session\(([^,]+),(\d+),\w*Map\((.*)\),(OK|KO),.*""".r
      s match {
        case Attrs(scenario, userId, attrs, _) =>
          val lines = attrs.split(", (?=[\\w.-]+ -> )").toSeq
            .filterNot(_.startsWith("gatling."))
            .map(_.replaceFirst(" -> ", " = "))
            .sorted
          (Seq(s"scenario = $scenario", s"userId = $userId") ++ lines).mkString("\n")
        case other => other
      }
    }

    val text =
      s"""# $name: $status
         |# time:  ${TimeFmt.format(Instant.ofEpochMilli(ts))}
         |# error: ${if (error.isEmpty) "-" else error}
         |
         |==================== REQUEST (headers + body) ====================
         |${cleanRequest(section("HTTP request:"))}
         |
         |==================== RESPONSE (status, headers, body) ====================
         |${section("HTTP response:")}
         |
         |==================== SESSION (virtual user data) ====================
         |${cleanSession(section("Session:"))}
         |""".stripMargin

    target.foreach { path =>
      writer.execute { () =>
        try Files.write(path, Masking(text).getBytes(StandardCharsets.UTF_8))
        catch { case ex: Throwable => System.err.println(s"[sample-writer] cannot write $path: $ex") }
      }
    }
  }

  private def safe(s: String): String = {
    val cleaned = s.replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("_+", "_").stripPrefix("_").stripSuffix("_")
    if (cleaned.isEmpty) "unnamed" else cleaned
  }
}

/** Replaces values of sensitive headers, JSON fields and session attributes with ***. */
object Masking {
  private lazy val rules: Seq[(java.util.regex.Pattern, String)] = {
    val keys = PerfConfig.maskKeys.map(java.util.regex.Pattern.quote).mkString("|")
    Seq(
      s"(?im)^(\\s*(?:$keys)\\s*[:=]\\s*).+$$" -> "$1***",                 // header "Authorization: x" / session "token = x"
      s"(?i)(\"(?:$keys)\"\\s*:\\s*)\"[^\"]*\"" -> "$1\"***\"",             // JSON field   "password":"secret"
      s"(?i)(\\b(?:$keys)\\s*->\\s*)[^,)\\s]+" -> "$1***",                  // session      token -> abc
      "(?i)(Bearer\\s+)[A-Za-z0-9._~+/=-]+" -> "$1***"                      // any bearer token left
    ).map { case (re, rep) => java.util.regex.Pattern.compile(re) -> rep }
  }

  def apply(text: String): String = rules.foldLeft(text) { case (t, (p, rep)) => p.matcher(t).replaceAll(rep) }
}
