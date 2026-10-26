# sbt-task-timings

> ⚠️ **Experimental diagnostic tool.** This plugin is primarily used to investigate sbt build
> and IntelliJ project import performance. Support and contributions are handled on a best effort
> basis, with no commitments to response times, compatibility, future features, or release schedules.
> Issues and pull requests are welcome.

An sbt plugin that records task execution times and writes outputs after each command: an
aggregated JSON timing report, a timeline trace in Chrome Trace Event Format, and a one-click
Perfetto launcher page for the trace.

## What it does

sbt-task-timings hooks into sbt's `ExecuteProgress` API to record per-task execution timings.
From one recording it produces complementary views, written to temporary files after each
command completes:

- an **aggregated timing report** (JSON) — timing statistics (count, total duration, average, min,
  max) per task, across all projects and commands — see [Aggregated timing report](#aggregated-timing-report);
- a **timeline trace** (Chrome Trace Event Format) — every task run drawn on the executor thread it
  ran on, for inspecting parallelism and bottlenecks in a trace viewer — see
  [Timeline trace](#timeline-trace-chrome-trace-event-format);
- a **Perfetto launcher** (HTML) — a self-contained page next to the trace that opens it in
  [ui.perfetto.dev](https://ui.perfetto.dev) with one click — see
  [Open in Perfetto with one click](#open-in-perfetto-with-one-click).

## Requirements

The plugin is cross-published for both sbt 1.x and sbt 2.x; the right artifact is selected
automatically by the sbt version that resolves it, so the `addSbtPlugin` line below is the same
either way.

| sbt   | JDK |
|-------|-----|
| 1.9+  | 11+ |
| 2.x   | 17+ |

The JDK floor differs by sbt version - the sbt 1.x artifact is JDK 11 bytecode, while the sbt 2.x
artifact is JDK 17 bytecode (sbt 2 itself requires JDK 17+).

## Setup

Add the plugin to `project/plugins.sbt`:

```scala
addSbtPlugin("org.jetbrains.scala" % "sbt-task-timings" % "<version>")
```

## Aggregated timing report

After each command, the plugin writes the aggregated report to a temporary file and logs the path:

```
[info] [sbt-task-timings] Timing summary: file:///tmp/sbt-task-timings-report-1718000000000.json
```

Example JSON output:

```json
{
  "label": "Task Timing Summary",
  "threshold": 0,
  "unit": "ms",
  "entries": [
    {
      "name": "compile",
      "stat": {
        "count": 2,
        "duration": 1234,
        "avg": 617,
        "min": 580,
        "max": 654
      }
    }
  ]
}
```

All timing values are in the configured unit (milliseconds by default). The `unit` field records which one.

## How it differs from sbt's built-in task timings

sbt's native `-Dsbt.task.timings=true` reports every scoped task invocation separately:

```
[info]   root / Compile / compileInputs                           :    0 ms
[info]   root / Test / compileInputs                              :    0 ms
[info]   root / Compile / externalHooks                           :    0 ms
[info]   root / Test / externalHooks                              :    0 ms
[info]   root / Compile / compileAnalysisFile                     :    0 ms
[info]   root / Test / compileAnalysisFile                        :    0 ms
...
```

In complex tasks this produces hundreds of lines, making it hard to spot actual bottlenecks. sbt-task-timings groups all scoped invocations of the same task under a single label (e.g. all `root / Compile / compile`, `root / Test / compile`, `sub / Compile / compile` are merged into one `compile` entry). This gives a compact summary focused on which tasks are expensive, not which scope they ran in.

The aggregated statistics per task are:
- **count** - number of distinct scoped keys that resolved to this task label (e.g. `root / Compile / compile` and `root / Test / compile` are two scoped keys both labelled `compile`)
- **duration** - total wall-clock time across all scoped keys (sum)
- **avg** - average duration per scoped key (`duration / count`)
- **min / max** - shortest and longest scoped-key duration (where each scoped key's duration is the sum of all internal `Task` object times attributed to it)

## Configuration

Filter out tasks below a duration threshold, choose the time unit durations are reported and
compared in, and toggle the timeline trace file. The unit and threshold apply to both outputs:

```
-Dsbt.task.timings.unit=ns|us|ms|s       # default: ms
-Dsbt.task.timings.threshold=<n>         # default: 0, expressed in the chosen unit
-Dsbt.task.timings.trace=true|false           # default: true; set false to skip the timeline trace file
-Dsbt.task.timings.trace.html=true|false      # default: true; set false to skip the Perfetto launcher HTML
                                         # (irrelevant when sbt.task.timings.trace=false)
-Dsbt.task.timings.trace.plumbing=true|false  # default: true; move micro "plumbing" slices to a collapsed
                                         # "sbt plumbing" group (see "Plumbing tracks" below)
```

Each task invocation's duration is first converted into the configured unit, then compared against
the threshold individually before aggregation into label groups. Tasks whose duration (in that unit)
is at or below the threshold are excluded. Both properties, and this convert-then-filter behavior,
match sbt's native `-Dsbt.task.timings=true` reporting.

For example, `-Dsbt.task.timings.unit=s -Dsbt.task.timings.threshold=1` keeps only tasks that took
more than one second; `-Dsbt.task.timings.unit=ms -Dsbt.task.timings.threshold=1000` is equivalent.

Note: conversion to the unit uses integer division, so a task shorter than one whole unit truncates
to `0` and is excluded at the default threshold of `0` — e.g. with `unit=ms` a sub-millisecond task
becomes `0 ms`, and with `unit=s` a 900 ms task becomes `0 s`. Use a negative threshold (e.g., `-1`)
to capture all tasks regardless of unit.

## Timeline trace (Chrome Trace Event Format)

Alongside the aggregated timing report, the plugin writes a timeline trace in the
[Chrome Trace Event Format](https://docs.google.com/document/d/1CvAClvFfyA5R-PhYUmn5OOQtYMH4h6I0nSsKchNAySU):

```
[info] [sbt-task-timings] Timeline data (Chrome Trace Event Format): file:///tmp/sbt-task-timings-trace-1718000000000.json
[info] [sbt-task-timings] Open timeline in browser → file:///tmp/sbt-task-timings-trace-1718000000001.html
```

You can open this file in a trace viewer, e.g. [ui.perfetto.dev](https://ui.perfetto.dev). It shows the
build as a timeline: time runs left to right, and each row is one of sbt's executor threads. Every box
on a row is a piece of work that sbt ran — a **slice** in trace-viewer terms. When sbt builds your project it 
turns the requested tasks into a graph of smaller steps and runs them across those threads; each slice is one of those steps as it
executed (see [What a slice is](#what-a-slice-is) below). Micro "plumbing" slices are moved to a
collapsed group at the bottom — see [Plumbing tracks](#plumbing-tracks).

### What a slice is

A slice is usually *not* a whole scoped task like `root / Compile / unmanagedClasspath`. To run a single
scoped task, sbt often expands it into several `Task` nodes in the task graph — e.g.
`Def.taskDyn { …; Def.task { … } }` becomes a body node plus a continuation node, plus a few tiny
internal nodes. Each `Task` node is drawn as its own slice, and they all carry the same fully qualified
scoped key in `args.scopedKey`. So one scoped task usually appears as several slices — that's expected,
and it's what lets the trace show real parallelism, gaps, and the critical path instead of the report's
totals.

Sometimes, though, a scoped task *is* a single slice: a plain task that expands to one `Task` node runs in one go.

### Plumbing tracks

Most of a task's slices are micro "plumbing" steps (dependency joins, `Def.taskDyn` machinery). To
keep the timeline readable, the plugin moves them to a collapsed **`sbt plumbing`** group at the
bottom of the timeline; the **`sbt tasks`** group with the real work is expanded automatically when
opened via the launcher.

- A slice counts as plumbing when it is **both** under 10% of its task's total time **and** under 1 ms.
- Each task always keeps at least its longest slice in `sbt tasks`.
- Nothing is dropped: plumbing slices keep their real times and scoped key (with `cat: "plumbing"`),
  so a task's slices across both groups still sum back to its report row.
- Set `-Dsbt.task.timings.trace.plumbing=false` to keep every slice on its real thread track instead.

### Why slices below the threshold can still appear

The threshold is applied per scoped key, with the same rule the report uses: a key is kept when the
**sum of all its slices**, in the chosen unit, is above the threshold. Once a key is kept, all of
its slices are written — even ones that alone fall below the threshold; the micro ones simply land
in the `sbt plumbing` group. So the total duration of all slices for a scoped key is the same as the
duration shown for it in the aggregated report.

### Open in Perfetto with one click

Next to the trace, the plugin writes a sibling `sbt-task-timings-trace-<unique-id>.html` launcher page with
the trace JSON embedded inside it. Click its `file:///...html` link in the sbt output and press
**Open in Perfetto**: the trace loads directly into [ui.perfetto.dev](https://ui.perfetto.dev) via
Perfetto's `postMessage` deep-link API — the [approach from Perfetto's official
docs](https://perfetto.dev/docs/visualization/deep-linking-to-perfetto-ui).

If your browser blocks the popup, allow popups for the page and click again — the page also shows the
raw trace path as a manual fallback.

Reports and traces contain project and task names; the launcher HTML also contains the local trace
file path. Review these files before sharing them. Clicking **Open in Perfetto** passes the trace to
the web application at [ui.perfetto.dev](https://ui.perfetto.dev).

To skip the launcher (and only get the trace JSON), set `-Dsbt.task.timings.trace.html=false`.

### Analyzing a trace with AI

Instead of reading the timeline by eye, you can let an AI tool analyze the trace for you. Perfetto ships
[AI plugins](https://perfetto.dev/docs/getting-started/using-ai) for several agents (e.g., Claude Code).
They can be very useful for spotting bottlenecks or identifying different characteristics of the trace.
