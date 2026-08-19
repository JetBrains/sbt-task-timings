# Scripted Tests

[sbt scripted tests](https://www.scala-sbt.org/1.x/docs/Testing-sbt-plugins.html) ([2.x](https://www.scala-sbt.org/2.x/docs/en/reference/scripted.html)) for `sbt-profile-plugin`. Each test runs a real sbt build in a sandbox and validates the plugin's timing report.

Every fixture runs against both sbt 1.12.11 and sbt 2.0.6 — the Scala version selects the sbt
axis (2.12 → sbt 1.x, 3 → sbt 2.x).

## Tests

| Test | Description                                                                                                                                                                                                                                                                                                                                     |
|------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `comparison-with-timings` | Multi-project task graph (`slowTask`, `mediumTask`, `fastTask`, `runAll`) with fixed `Thread.sleep` delays. Validates task presence, count, and timing statistics (duration, avg, min, max) with +-15ms tolerance against a committed `expected-timings.json`.                                                                                  |
| `comparison-with-count-test` | Runs `root/test` on a ScalaTest project. Validates that the plugin captures the same task labels and counts as sbt's native `-Dsbt.task.timings=true` output, compared against a per-sbt-version reference map. Times are not compared.                                                                                                         |
| `anon-task-timings` | Multi-project task graph using `Def.taskDyn` to create anonymous continuation tasks at runtime. Validates that continuation durations are attributed to named parents (not leaked as `<anon-...>` entries), task counts are not inflated by internal `Task` objects, and min/avg/max statistics are correct across 3 distinct per-key values.   |
| `threshold-units` | A long (~20s) and a short (~2s) task profiled under `-Dsbt.task.timings.unit`. Validates that the threshold is compared against each task's duration **in the configured unit**: with `unit=s, threshold=5` the short task is excluded, but with the same threshold number under `unit=ms` it is kept — proving the `unit` property is honored. |
| `trace-dynamic-tasks` | Runs a `Def.taskDyn` task (50ms body + 50ms continuation) with `threshold=-1`. Validates that the trace file contains multiple slices for `Def.taskDyn` even though the aggregate report collapses it to one.                                                                                                                                   |
| `trace-filtering` | Validates that changing the threshold unit changes which tasks show up in the trace. A ~50ms `flipTask` at `threshold=100` appears under `unit=us` but not under `unit=ms`.                                                                                                                                                                     |
| `trace-sub-threshold-slices` | Validates that the threshold gates on a scoped key's total time, not each slice. A `Def.taskDyn` (150ms + 50ms, one key) sums to ~200ms at `threshold=100, unit=ms`, so all its slices are traced — including the 50ms one that alone is below the threshold.                                                                                   |
| `trace-perfetto-launcher` | Validates the Perfetto launcher HTML written next to the trace: it exists, embeds the exact same `traceEvents` as the sibling trace JSON, carries correct metadata (trace file name/path), contains the ui.perfetto.dev PING/PONG handshake code, and has no unresolved template placeholders.                                                  |
| `trace-plumbing-track` | Validates plumbing routing (`sbt.profile.trace.plumbing`, on by default). Flag off: no `cat=plumbing` slices, synthetic tids, or plumbing metadata. Flag on: same per-key summary as flag off, every slice routed per the rule into the `sbt plumbing` process group on `"<thread> (plumbing)"` tracks.                                         |

## Running

From the repository root:

```bash
# Run all tests, on both sbt axes (sbt 1.12.11 and sbt 2.0.6)
sbt +plugin/scripted

# Run all tests on a single axis
sbt "++2.12.21 plugin/scripted"   # sbt 1.x only
sbt "++3.8.4 plugin/scripted"     # sbt 2.x only

# Run a single test (defaults to the sbt 1.x axis)
sbt "plugin/scripted sbt-profile/comparison-with-count-test"

# Wildcard
sbt "plugin/scripted sbt-profile/comparison*"
```

The sbt 2.x requires JDK 17+.
