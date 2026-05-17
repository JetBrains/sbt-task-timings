ThisBuild / scalaVersion := "3.8.4"

libraryDependencies ++= Seq(
  "org.scalatest"  %% "scalatest"       % "3.2.19"  % Test,
  "com.github.sbt"  % "junit-interface" % "0.13.3"  % Test
)

val compareWithSbtNativeCount = taskKey[Unit]("Compare plugin report label counts against sbt native output")

lazy val root = (project in file("."))
  .settings(
    name := "comparison-with-count-test",

    compareWithSbtNativeCount := {
      val log = streams.value.log

      // sbt does not print a bare sys.error message inline (it's deferred to `last`), so always
      // log the reason first — log output is forwarded to the scripted console.
      def fail(msg: String): Unit = {
        log.error(s"[compareWithSbtNativeCount] $msg")
        sys.error(s"[compareWithSbtNativeCount] $msg")
      }

      val propKey = "sbt.profile.last.report"
      if (!sys.props.contains(propKey))
        fail(s"System property '$propKey' is not set. Did you run root/test first?")

      val reportPath = sys.props(propKey)
      val reportFile = new java.io.File(reportPath)
      if (!reportFile.exists()) fail(s"Report file does not exist: $reportPath")

      val report = sbt.profile.plugin.impl.TimingReport.read(reportFile)

      if (report.entries.isEmpty) fail(s"No entries found in timing report: $reportPath")
      log.info(s"[compareWithSbtNativeCount] Parsed ${report.entries.size} entries from plugin report.")

      // Reference map: lowercase label -> expected count
      // Derived from sbt native -Dsbt.task.timings=true output for `root/test`.
      // The <anon-*> entry is excluded.
      val refMap: Map[String, Int] = Map(
        // count = 4
        "allinputpathsandattributes" -> 4,
        "inputfilestamps" -> 4,
        // count = 3
        "classpathconfiguration" -> 3,
        "exportedproducts" -> 3,
        "incoptions" -> 3,
        "productdirectories" -> 3,
        "products" -> 3,
        "scalacoptions" -> 3,
        "testlisteners" -> 3,
        "unmanagedjars" -> 3,
        // count = 2
        "auxiliaryclassfiles" -> 2,
        "bspreporter" -> 2,
        "classpathentrydefinesclassvf" -> 2,
        "compile" -> 2,
        "compileanalysisfile" -> 2,
        "compileanalysisfilename" -> 2,
        "compileincremental" -> 2,
        "compileincsetup" -> 2,
        "compileinputs" -> 2,
        "compileoptions" -> 2,
        "compileoutputs" -> 2,
        "compileprogress" -> 2,
        "compilerreporter" -> 2,
        "compilescalabackend" -> 2,
        "compilesplit" -> 2,
        "copyresources" -> 2,
        "credentials" -> 2,
        "csrconfiguration" -> 2,
        "csrresolvers" -> 2,
        "dependencyclasspath" -> 2,
        "dependencypicklepath" -> 2,
        "dependencyresolution" -> 2,
        "dependencyvirtualclasspath" -> 2,
        "discoveredmainclasses" -> 2,
        "discoveredsbtplugins" -> 2,
        "dynamicfileoutputs" -> 2,
        "earlycompileanalysisfile" -> 2,
        "earlyoutputping" -> 2,
        "externaldependencyclasspath" -> 2,
        "externalhooks" -> 2,
        "internaldependencyclasspath" -> 2,
        "managedclasspath" -> 2,
        "managedresources" -> 2,
        "managedsources" -> 2,
        "manipulatebytecode" -> 2,
        "previouscompile" -> 2,
        "resources" -> 2,
        "sources" -> 2,
        "testoptions" -> 2,
        "unmanagedclasspath" -> 2,
        "unmanagedresources" -> 2,
        "unmanagedsources" -> 2,
        // count = 1
        "allcredentials" -> 1,
        "alldependencies" -> 1,
        "bootresolvers" -> 1,
        "compilers" -> 1,
        "csrextracredentials" -> 1,
        "csrextraprojects" -> 1,
        "csrfallbackdependencies" -> 1,
        "csrinterprojectdependencies" -> 1,
        "csrlogger" -> 1,
        "csrproject" -> 1,
        "csrrecursiveresolvers" -> 1,
        "definedtestnames" -> 1,
        "definedtests" -> 1,
        "dependencyclasspathfiles" -> 1,
        "dependencypositions" -> 1,
        "envvars" -> 1,
        "executetests" -> 1,
        "executionroots" -> 1,
        "externalresolvers" -> 1,
        "extraincoptions" -> 1,
        "filetreeview" -> 1,
        "forkoptions" -> 1,
        "fullclasspath" -> 1,
        "fullresolvers" -> 1,
        "ivyconfiguration" -> 1,
        "ivymodule" -> 1,
        "ivysbt" -> 1,
        "javacoptions" -> 1,
        "javaoptions" -> 1,
        "loadedtestframeworks" -> 1,
        "managedfilestampcache" -> 1,
        "modulesettings" -> 1,
        "otherresolvers" -> 1,
        "outputfilestamps" -> 1,
        "projectdependencies" -> 1,
        "projectdescriptors" -> 1,
        "projectresolver" -> 1,
        "publishto" -> 1,
        "reusablestamper" -> 1,
        "scalacompilerbridgebinaryjar" -> 1,
        "scalacompilerbridgedependencyresolution" -> 1,
        "scalainstance" -> 1,
        "skip" -> 1,
        "sourcepositionmappers" -> 1,
        "state" -> 1,
        "streams-manager" -> 1,
        "tempscalatest" -> 1,
        "test" -> 1,
        "testexecution" -> 1,
        "testgrouping" -> 1,
        "testloader" -> 1,
        "transitiveupdate" -> 1,
        "unresolvedwarningconfiguration" -> 1,
        "update" -> 1,
        "updatecachename" -> 1
      )

      // Filter out anonymous entries from plugin report
      val pluginEntries = report.entries.filterNot(_.name.startsWith("<anon-"))
      val pluginMap = pluginEntries.map(e => e.name.toLowerCase -> e).toMap
      val pluginKeys = pluginMap.keySet
      val refKeys = refMap.keySet
      val errors = scala.collection.mutable.ListBuffer.empty[String]

      // Check 1: every non-anonymous plugin entry must exist in refMap
      for (entry <- pluginEntries)
        if (!refKeys.contains(entry.name.toLowerCase))
          errors += s"[check1] '${entry.name}' is in plugin report but NOT in reference map."

      // Check 2: every refMap key must exist in the plugin entries
      for (k <- refKeys)
        if (!pluginKeys.contains(k))
          errors += s"[check2] '$k' is in reference map but NOT in plugin report."

      // Check 3: for matched entries, count must agree
      for (entry <- pluginEntries; expCount <- refMap.get(entry.name.toLowerCase)) {
        if (entry.stat.count != expCount)
          errors += s"[check3] '${entry.name}': count expected=$expCount actual=${entry.stat.count}"
      }

      if (errors.nonEmpty) {
        errors.foreach(e => log.error(s"[compareWithSbtNativeCount] $e"))
        fail(s"FAILED with ${errors.size} error(s): ${errors.mkString("; ")}")
      } else {
        log.info(s"[compareWithSbtNativeCount] PASSED – all ${refMap.size} labels matched with correct counts.")
      }
    }
  )
