/**
 * Scripted-test helper asserting how slices are ROUTED across tracks (real vs synthetic plumbing),
 * complementing TraceCompare which deliberately ignores `tid` and `cat`.
 */
object PlumbingTraceCheck {

  /** Mirrors the plugin's offset: plumbing tid = real tid + 2^20 (kept within Perfetto's 32-bit tid range). */
  val PlumbingTidOffset: Long = 1L << 20

  private def readText(file: java.io.File): String = {
    val src = scala.io.Source.fromFile(file)(scala.io.Codec.UTF8)
    try src.mkString
    finally src.close()
  }

  private def events(file: java.io.File): Seq[ujson.Value] =
    ujson.read(readText(file))("traceEvents").arr.toSeq

  private def sliceEvents(evs: Seq[ujson.Value]): Seq[ujson.Value] =
    evs.filter(e => e.obj.get("ph").map(_.str).contains("X"))

  private def metaEvents(evs: Seq[ujson.Value]): Seq[ujson.Value] =
    evs.filter(e => e.obj.get("ph").map(_.str).contains("M"))

  private def threadNameEvents(evs: Seq[ujson.Value]): Seq[ujson.Value] =
    metaEvents(evs).filter(_("name").str == "thread_name")

  /** Flag off (default): the trace must carry no plumbing routing artifacts at all. */
  def assertNoPlumbing(traceFile: java.io.File): Seq[String] = {
    val evs = events(traceFile)
    val diffs = scala.collection.mutable.ListBuffer.empty[String]

    sliceEvents(evs).filter(_("cat").str == "plumbing").foreach { e =>
      diffs += s"unexpected cat=plumbing slice '${e("name").str}' with the flag off"
    }
    evs.filter(e => e.obj.get("tid").exists(_.num.toLong >= PlumbingTidOffset)).foreach { e =>
      diffs += s"unexpected synthetic tid ${e("tid").num.toLong} with the flag off"
    }
    evs.filter(e => e.obj.get("pid").exists(_.num.toInt != 0)).foreach { e =>
      diffs += s"unexpected non-zero pid ${e("pid").num.toInt} with the flag off"
    }
    metaEvents(evs).filterNot(_("name").str == "thread_name").foreach { m =>
      diffs += s"unexpected '${m("name").str}' metadata with the flag off"
    }
    threadNameEvents(evs).filter(_("args")("name").str.contains("(plumbing)")).foreach { m =>
      diffs += s"unexpected '(plumbing)' thread_name metadata '${m("args")("name").str}' with the flag off"
    }

    diffs.toSeq
  }

  /**
   * Flag on: every slice of `scopedKey` must be routed per the documented rule — plumbing iff its
   * duration is BOTH below a 10% share of the key's total AND below 1ms — with plumbing slices on
   * synthetic per-thread `"<thread> (plumbing)"` tracks and main slices on real tracks. Counts are
   * NOT hardcoded: whether a micro instance crosses the 1ms cap depends on machine timing, so the
   * assertion derives the expected class of each slice from its actual emitted duration.
   *
   * At least one plumbing slice must exist, otherwise the run never exercised the routing.
   *
   * @param scopedKey               the scoped key whose slices are checked, e.g. `root / plumbDyn`
   * @param requiredMainDurationsMs the sleeps of the task body and its continuation, in milliseconds.
   *                                Each one must show up as a main slice (never as plumbing). This
   *                                proves the routing only moved the tiny internal slices and did
   *                                not lose or reroute the real work.
   */
  def assertPlumbingRouting(
      traceFile: java.io.File,
      scopedKey: String,
      requiredMainDurationsMs: Seq[Double],
      bounds: TimingBounds
  ): Seq[String] = {
    val evs = events(traceFile)
    val diffs = scala.collection.mutable.ListBuffer.empty[String]

    val slices = sliceEvents(evs).filter(_("args")("scopedKey").str == scopedKey)
    val totalMicros = slices.map(_("dur").num).sum

    // The routing law, from each slice's actual duration (µs).
    def shouldBePlumbing(durMicros: Double): Boolean =
      durMicros < 1000.0 && durMicros * 10 < totalMicros

    slices.foreach { e =>
      val cat = e("cat").str
      val dur = e("dur").num
      val tid = e("tid").num.toLong
      val pid = e("pid").num.toInt
      val expectedCat = if (shouldBePlumbing(dur)) "plumbing" else "task"
      if (cat != expectedCat)
        diffs += f"'$scopedKey': slice of ${dur}%.1fµs (total ${totalMicros}%.1fµs) has cat=$cat, expected $expectedCat"
      val onSyntheticTrack = tid >= PlumbingTidOffset
      if (onSyntheticTrack != (cat == "plumbing"))
        diffs += s"'$scopedKey': cat=$cat slice on the wrong track kind (tid=$tid)"
      val expectedPid = if (cat == "plumbing") 1 else 0
      if (pid != expectedPid)
        diffs += s"'$scopedKey': cat=$cat slice in the wrong process group (pid=$pid, expected $expectedPid)"
    }

    val mains = slices.filter(_("cat").str == "task")
    val plumbing = slices.filter(_("cat").str == "plumbing")

    // The scenario's heavyweight instances must be among the mains.
    val mainDurs = mains.map(_("dur").num / 1000.0)
    requiredMainDurationsMs.foreach { x =>
      if (!mainDurs.exists(y => bounds.accepts(x, y)))
        diffs += f"'$scopedKey': no main slice inside ${bounds.describe} of expected ${x}%.1fms (mains: ${mainDurs.sorted.mkString(", ")})"
    }
    if (plumbing.isEmpty)
      diffs += s"'$scopedKey': no plumbing slice at all — the scenario did not exercise the routing"

    // Plumbing tracks must be named after their real thread.
    val metaByTid = threadNameEvents(evs).map(m => m("tid").num.toLong -> m("args")("name").str).toMap
    plumbing.foreach { e =>
      val tid = e("tid").num.toLong
      metaByTid.get(tid) match {
        case None =>
          diffs += s"'$scopedKey': no thread_name metadata for plumbing tid $tid"
        case Some(name) =>
          if (!name.endsWith(" (plumbing)"))
            diffs += s"'$scopedKey': plumbing track name '$name' does not end with ' (plumbing)'"
          // When the real thread also drew slices, the names must correspond exactly.
          metaByTid.get(tid - PlumbingTidOffset).foreach { realName =>
            if (name != realName + " (plumbing)")
              diffs += s"'$scopedKey': plumbing track '$name' does not match its real track '$realName'"
          }
      }
    }

    // The two process groups must be named, with the plumbing group sorted after the main one.
    val processNames = metaEvents(evs).filter(_("name").str == "process_name")
      .map(m => m("pid").num.toInt -> m("args")("name").str).toMap
    val processSortIndexes = metaEvents(evs).filter(_("name").str == "process_sort_index")
      .map(m => m("pid").num.toInt -> m("args")("sort_index").num.toInt).toMap
    if (processNames.get(0) != Some("sbt tasks"))
      diffs += s"missing/wrong process_name for the main group: ${processNames.get(0)}"
    if (processNames.get(1) != Some("sbt plumbing"))
      diffs += s"missing/wrong process_name for the plumbing group: ${processNames.get(1)}"
    (processSortIndexes.get(0), processSortIndexes.get(1)) match {
      case (Some(main), Some(plumb)) =>
        if (main >= plumb) diffs += s"plumbing group not sorted after the main group (main=$main, plumbing=$plumb)"
      case _ =>
        diffs += s"missing process_sort_index metadata: $processSortIndexes"
    }

    diffs.toSeq
  }
}
