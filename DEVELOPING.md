# Developing sbt-task-timings

The plugin source lives in the `plugin` subproject and cross-builds for sbt 1.x (Scala 2.12) and
sbt 2.x (Scala 3). A bare `compile`/`publishLocal`/`test` acts only on the default axis (Scala 2.12 /
sbt 1.12.11); prefix with `+` to act on **both** axes.

The recommended JDK for development is JDK 17. It works for both sbt 2.x, which requires JDK 17+, 
and sbt 1.x, which targets JDK 11 bytecode via `-release 11` anyway.


## Build and publish locally

```bash
# Compile both axes
sbt +plugin/compile

# Publish both axes to the local repository
sbt +plugin/publishLocal
```

## Test

```bash
sbt +plugin/test

# Scripted tests on both axes (sbt 1.12.11 and sbt 2.0.6)
sbt +plugin/scripted
```

See `plugin/src/sbt-test/sbt-task-timings/README.md` for the scripted-test fixtures and how to run a
single axis or a single test.