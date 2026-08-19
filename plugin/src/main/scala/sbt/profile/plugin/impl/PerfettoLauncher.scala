package sbt.profile.plugin.impl

import scala.io.Source

/**
 * Renders the self-contained "open in Perfetto" HTML page for a Chrome trace. The trace JSON is
 * embedded in the page (a `file://` page cannot `fetch()` a sibling file due to CORS), and a
 * button posts it to https://ui.perfetto.dev via Perfetto's PING/PONG `postMessage` deep-link API.
 */
private[impl] object PerfettoLauncher {

  private val TemplatePath = "/sbt/profile/plugin/perfetto-launcher.html"

  def render(compactTraceJson: String, traceFileName: String, traceFilePath: String): String = {
    val meta = ujson.Obj("fileName" -> traceFileName, "path" -> traceFilePath)
    // Literal String.replace, not replaceAll: trace JSON contains `$` (Scala mangled names),
    // which regex replacement would treat as group references.
    template
      .replace("__TRACE_JSON__", escapeJsonForHtml(compactTraceJson))
      .replace("__TRACE_META__", escapeJsonForHtml(ujson.write(meta)))
  }

  /**
   * Makes a JSON document safe to embed inside a `<script>` block. In JSON, `<` can only occur
   * inside string literals, and `<` is a legal JSON string escape — so replacing every `<`
   * yields an equivalent JSON document containing no `<` at all, which neutralizes `</script>`,
   * `<!--`, and every other HTML-hazardous sequence in one move.
   */
  private[impl] def escapeJsonForHtml(json: String): String =
    json.replace("<", "\\u003c")

  private def template: String = {
    val is = getClass.getResourceAsStream(TemplatePath)
    if (is == null)
      throw new IllegalStateException(s"[sbt-profile] Missing classpath resource $TemplatePath — packaging bug")
    try {
      Source.fromInputStream(is, "UTF-8").mkString
    } finally {
      is.close()
    }
  }
}
