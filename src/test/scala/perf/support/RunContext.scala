package perf.support

import java.nio.file.{Files, Path, Paths}
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter


/**
 * One folder per run:
 *   <runDir>/OK/       first successful sample of each request name
 *   <runDir>/KO/       first N failed samples per request name + error message
 *   <runDir>/report/   Gatling HTML report (when started through run.sh)
 *   <runDir>/run.json, summary.txt, summary.json
 *
 * run.sh sets -DrunDir; when the simulation is started another way it falls back to target/runs/<timestamp>_local.
 */
object RunContext {

  lazy val dir: Path = {
    val d = sys.props.get("runDir").filter(_.nonEmpty).map(Paths.get(_)).getOrElse {
      val ts = LocalDateTime.now.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
      Paths.get("target", "runs", s"${ts}_local")
    }
    Files.createDirectories(d)
    d.toAbsolutePath
  }

  lazy val okDir: Path = Files.createDirectories(dir.resolve("OK"))
  lazy val koDir: Path = Files.createDirectories(dir.resolve("KO"))

  def write(name: String, content: String): Path =
    Files.writeString(dir.resolve(name), content)
}

/** Tiny JSON writer, enough for run.json / summary.json (no extra dependency). */
object Json {
  def apply(v: Any, indent: String = ""): String = v match {
    case null                => "null"
    case s: String           => quote(s)
    case b: Boolean          => b.toString
    case d: Double           => if (d.isNaN || d.isInfinite) "null" else BigDecimal(d).setScale(2, BigDecimal.RoundingMode.HALF_UP).toString
    case n: Number           => n.toString
    case m: Map[_, _] =>
      val in = indent + "  "
      m.map { case (k, x) => s"$in${quote(k.toString)}: ${apply(x, in)}" }.mkString("{\n", ",\n", s"\n$indent}")
    case s: Iterable[_] =>
      val in = indent + "  "
      if (s.isEmpty) "[]" else s.map(x => in + apply(x, in)).mkString("[\n", ",\n", s"\n$indent]")
    case other => quote(other.toString)
  }

  private def quote(s: String): String =
    "\"" + s.flatMap {
      case '"'  => "\\\""
      case '\\' => "\\\\"
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case c if c < ' ' => f"\\u${c.toInt}%04x"
      case c    => c.toString
    } + "\""
}
