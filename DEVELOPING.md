# Developing sbt-task-timings

The plugin source lives in the `plugin` subproject and cross-builds over three axes, one per sbt
version: sbt 1.9.0 (the supported floor), sbt 1.13.0 and sbt 2.0.7. A bare
`compile`/`publishLocal`/`test` acts only on the default axis (Scala 2.12.21); prefix with `+` to
act on **all three**.

## JDK

JDK 17 or newer is required for the scripted tests, and recommended for development. `compile`
and `test` alone should also work on JDK 11+.

## Build and publish locally

```bash
# Compile all three axes
sbt +plugin/compile

# Publish all three axes to the local repository
sbt +plugin/publishLocal
```

## Test

```bash
sbt +plugin/test

# Scripted tests on all three sbt versions (1.9.0, 1.13.0, 2.0.7)
sbt +plugin/scripted
```

See `plugin/src/sbt-test/sbt-task-timings/README.md` for the scripted-test fixtures and how to run a
single axis or a single test.