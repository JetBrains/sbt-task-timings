package sbt.tasktimings.impl

import java.nio.charset.StandardCharsets
import java.nio.file.{FileAlreadyExistsException, Files, Path}
import java.nio.file.attribute.{AclEntryPermission, AclEntryType, AclFileAttributeView, PosixFileAttributeView, PosixFilePermissions}
import org.scalatest.funsuite.AnyFunSuite

class ArtifactFilesSpec extends AnyFunSuite {
  private def assertOwnerOnly(path: Path): Unit = {
    if (Files.getFileStore(path).supportsFileAttributeView(classOf[PosixFileAttributeView])) {
      assert(Files.getPosixFilePermissions(path) == PosixFilePermissions.fromString("rw-------"))
    } else {
      val view = Files.getFileAttributeView(path, classOf[AclFileAttributeView])
      assert(view != null, "Expected POSIX permissions or an ACL")
      val entries = view.getAcl
      assert(entries.size() == 1)
      val entry = entries.get(0)
      assert(entry.`type`() == AclEntryType.ALLOW)
      assert(entry.principal() == view.getOwner)
      assert(entry.permissions().contains(AclEntryPermission.READ_DATA))
      assert(entry.permissions().contains(AclEntryPermission.WRITE_DATA))
    }
  }

  test("reports, traces and launchers have unique names, unchanged UTF-8 content and owner-only access") {
    val content = "diagnostic data: \u03bb \ud83d\udd0e\n"
    for (artifact <- Seq(TimingArtifact.Report, TimingArtifact.Trace, TimingArtifact.TraceLauncher)) {
      val first = ArtifactFiles.write(content, artifact).toPath
      try {
        val second = ArtifactFiles.write(content, artifact).toPath
        try {
          assert(first != second)
          for (path <- Seq(first, second)) {
            assert(path.getFileName.toString.startsWith(s"sbt-task-timings-${artifact.baseName}-"))
            assert(path.getFileName.toString.endsWith(s".${artifact.extension}"))
            assert(new String(Files.readAllBytes(path), StandardCharsets.UTF_8) == content)
            assertOwnerOnly(path)
          }
        } finally Files.deleteIfExists(second)
      } finally Files.deleteIfExists(first)
    }
  }

  test("an existing file is refused without changing its contents or permissions") {
    val path = ArtifactFiles.write("original", TimingArtifact.Report).toPath
    try {
      intercept[FileAlreadyExistsException] {
        ArtifactFiles.writeNew(path, "replacement")
      }
      assert(new String(Files.readAllBytes(path), StandardCharsets.UTF_8) == "original")
      assertOwnerOnly(path)
    } finally Files.deleteIfExists(path)
  }

  test("a symbolic link is refused without touching its target") {
    val directory = Files.createTempDirectory("sbt-task-timings-symlink-")
    val target = directory.resolve("target.json")
    val link = directory.resolve("link.json")
    try {
      // Creating symbolic links requires additional privileges on Windows.
      assume(Files.getFileStore(directory).supportsFileAttributeView(classOf[PosixFileAttributeView]))
      Files.write(target, "original".getBytes(StandardCharsets.UTF_8))
      Files.createSymbolicLink(link, target)
      intercept[FileAlreadyExistsException] {
        ArtifactFiles.writeNew(link, "replacement")
      }
      assert(Files.isSymbolicLink(link))
      assert(new String(Files.readAllBytes(target), StandardCharsets.UTF_8) == "original")
    } finally {
      Files.deleteIfExists(link)
      Files.deleteIfExists(target)
      Files.deleteIfExists(directory)
    }
  }
}
