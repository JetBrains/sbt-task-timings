/**
 * Scripted test's helper: validates the Perfetto launcher HTML written next to the trace JSON.
 * The launcher must embed the exact same trace (as parsed JSON) and carry the Perfetto deep-link handshake code.
 */
object LauncherCheck {

  private def readText(file: java.io.File): String = {
    val src = scala.io.Source.fromFile(file)(scala.io.Codec.UTF8)
    try src.mkString
    finally src.close()
  }

  /**
   * The content of the `<script type="application/json" id="...">` block. Extraction by string
   * scanning is safe because the plugin escapes every `<` in the embedded JSON, so the first
   * closing `</script>` after the block opens is the block's own.
   */
  private def embeddedJson(html: String, id: String): Either[String, String] = {
    val open = html.indexOf(s"""id="$id"""")
    if (open < 0) Left(s"no script block with id=$id")
    else {
      val start = html.indexOf(">", open) + 1
      val end = html.indexOf("</script>", start)
      if (end < 0) Left(s"unterminated script block id=$id")
      else Right(html.substring(start, end))
    }
  }

  /** Validate the launcher HTML against the trace JSON it was generated from. Returns diffs (empty ⇒ ok). */
  def check(htmlFile: java.io.File, traceFile: java.io.File): Seq[String] = {
    val html = readText(htmlFile)
    val diffs = scala.collection.mutable.ListBuffer.empty[String]

    if (!htmlFile.getName.matches("""sbt-task-timings-trace-\d+\.html"""))
      diffs += s"unexpected launcher file name: ${htmlFile.getName}"

    if (html.contains("__TRACE_JSON__") || html.contains("__TRACE_META__"))
      diffs += "unresolved __TRACE_*__ placeholder in launcher HTML"

    Seq("https://ui.perfetto.dev", "PING", "PONG", "postMessage", "TextEncoder").foreach { marker =>
      if (!html.contains(marker)) diffs += s"missing handshake marker: $marker"
    }

    embeddedJson(html, "trace-data") match {
      case Left(err) => diffs += err
      case Right(embedded) =>
        val embeddedEvents = ujson.read(embedded)("traceEvents")
        val traceEvents = ujson.read(readText(traceFile))("traceEvents")
        if (embeddedEvents != traceEvents)
          diffs += "embedded traceEvents differ from the sibling trace JSON"
    }

    embeddedJson(html, "trace-meta") match {
      case Left(err) => diffs += err
      case Right(embedded) =>
        val meta = ujson.read(embedded)
        if (meta("fileName").str != traceFile.getName)
          diffs += s"meta.fileName expected=${traceFile.getName} actual=${meta("fileName").str}"
        if (meta("path").str != traceFile.getAbsolutePath)
          diffs += s"meta.path expected=${traceFile.getAbsolutePath} actual=${meta("path").str}"
    }

    diffs.toSeq
  }
}
