# sbt-profile-plugin

An sbt plugin that profiles task execution times and writes a JSON timing report.

## What it does

sbt-profile-plugin hooks into sbt's `ExecuteProgress` API to record per-task execution timings. It aggregates timing statistics (count, total duration, average, min, max) across all projects and commands, then writes a JSON report to a temporary file after each command completes.

## Setup

Add the plugin to `project/plugins.sbt`:

```scala
addSbtPlugin("io.github.azdrojowa123" % "sbt-profile-plugin" % "<version>")
```

The plugin auto-activates on all projects. No `enablePlugins` call is needed.

## Output

After each command, the plugin writes a JSON timing report to a temporary file and logs the path:

```
[info] [sbt-profile] Timing report written to /tmp/sbt-profile-1718000000000.json
```

During scripted tests, the file path is also exposed via the system property `sbt.profile.last.report`.
This is only set when the plugin detects sbt's built-in `sbt.scripted` flag (which the scripted test
runner sets to `true` in the forked test JVM); it is intentionally not set in normal production runs.

Example JSON output:

```json
{
  "label": "Task Timing Summary",
  "thresholdMs": 0,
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

All timing values are in milliseconds.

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

In complex tasks this produces hundreds of lines, making it hard to spot actual bottlenecks. sbt-profile-plugin groups all scoped invocations of the same task under a single label (e.g. all `root / Compile / compile`, `root / Test / compile`, `sub / Compile / compile` are merged into one `compile` entry). This gives a compact summary focused on which tasks are expensive, not which scope they ran in.

The aggregated statistics per task are:
- **count** -- number of distinct scoped keys that resolved to this task label (e.g. `root / Compile / compile` and `root / Test / compile` are two scoped keys both labelled `compile`)
- **duration** -- total wall-clock time across all scoped keys (sum)
- **avg** -- average duration per scoped key (`duration / count`)
- **min / max** -- shortest and longest scoped-key duration (where each scoped key's duration is the sum of all internal `Task` object times attributed to it)

## Configuration

Filter out tasks below a duration threshold (in milliseconds) by setting:

```
-Dsbt.task.timings.threshold=<ms>
```

The default threshold is `0`. Each task invocation is compared against the threshold individually before aggregation into label groups. Tasks whose duration in milliseconds is at or below the threshold are excluded. This matches sbt's native `-Dsbt.task.timings=true` filtering behavior.
Note: with threshold `0`, tasks completing in under 1ms are excluded because integer division of nanoseconds to milliseconds yields `0`. Use a negative threshold (e.g., `-1`) to capture all tasks.

## Current limitations
sbt 2.x is not supported yet.
