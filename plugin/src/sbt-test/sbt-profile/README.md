# Scripted Tests

[sbt scripted tests](https://www.scala-sbt.org/1.x/docs/Testing-sbt-plugins.html) for `sbt-profile-plugin`. Each test runs a real sbt build in a sandbox and validates the plugin's timing report.

## Tests

| Test | Description                                                                                                                                                                                                                                                                                                                              |
|------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `comparison-with-timings` | Multi-project task graph (`slowTask`, `mediumTask`, `fastTask`, `runAll`) with fixed `Thread.sleep` delays. Validates task presence, count, and timing statistics (duration, avg, min, max) with +-20ms tolerance against a hardcoded reference.                                                                                         |
| `comparison-with-count-test` | Runs `root/test` on a Scala 3 project with ScalaTest. Validates that the plugin captures the same 107 task labels and counts as sbt's native `-Dsbt.task.timings=true` output. Times are not compared.                                                                                                                                   |
| `anon-task-timings` | Multi-project task graph using `Def.taskDyn` to create anonymous continuation tasks at runtime. Validates that continuation durations are attributed to named parents (not leaked as `<anon-...>` entries), task counts are not inflated by internal `Task` objects, and min/avg/max statistics are correct across 3 distinct per-key values. |
| `threshold-units` | A 20s and a 2s task profiled under `-Dsbt.task.timings.unit`. Validates that the threshold is compared against each task's duration **in the configured unit**: with `unit=s, threshold=5` the 2s task is excluded, but with the same threshold number under `unit=ms` it is kept — proving the `unit` property is honored (and the report records it). |
| `trace-dynamic-tasks` | Runs a `Def.taskDyn` task (50ms body + 50ms continuation) with `threshold=-1`. Validates that the trace file contains multiple slices for `Def.taskDyn` even though the aggregate report collapses it to one. Compares the produced trace against a committed `expected-trace.json`.                                                |
| `trace-filtering` | Validates that changing the threshold unit changes which tasks show up in the trace. The same 50ms `flipTask` at `threshold=100` appears under `unit=us` but not under `unit=ms`.                                                                                                                                                        |
| `trace-sub-threshold-slices` | Validates that the threshold gates on a scoped key's total time, not each slice. A `Def.taskDyn` (150ms + 50ms, one key) sums to ~200ms at `threshold=100, unit=ms`, so all its slices are traced — including the 50ms one that alone is below the threshold.                                                                            |

## Running

From the repository root:

```bash

# Run all tests
sbt plugin/scripted

# Run a single test
sbt "plugin/scripted sbt-profile/comparison-with-count-test"

# Wildcard
sbt "plugin/scripted sbt-profile/comparison*"
```
