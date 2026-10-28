Compile / unmanagedSourceDirectories += {
  val key = "scripted.shared.dir"
  sys.props.get(key) match {
    case Some(dir) => new java.io.File(dir)
    case None      => sys.error(s"System property '$key' is not set. Run this fixture via `sbt plugin/scripted`.")
  }
}
