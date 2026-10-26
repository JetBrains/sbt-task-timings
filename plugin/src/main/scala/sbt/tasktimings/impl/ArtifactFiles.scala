package sbt.tasktimings.impl

import java.io.{File, IOException}
import java.nio.channels.Channels
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, LinkOption, Path, Paths, StandardOpenOption}
import java.nio.file.attribute.{AclEntry, AclEntryPermission, AclEntryType, AclFileAttributeView, FileAttribute, PosixFileAttributeView, PosixFilePermissions}
import java.security.SecureRandom
import java.util.{Collections, EnumSet}
import scala.util.control.NonFatal

/** Creates diagnostic files without exposing their contents to other local accounts. */
private[impl] object ArtifactFiles {
  private val random = new SecureRandom

  def write(content: String, artifact: TimingArtifact): File = {
    val identifier = java.lang.Long.toUnsignedString(random.nextLong())
    val path = Paths.get(System.getProperty("java.io.tmpdir")).toAbsolutePath.resolve(
      s"sbt-task-timings-${artifact.baseName}-$identifier.${artifact.extension}")
    writeNew(path, content)
    path.toFile
  }

  def writeNew(path: Path, content: String): Unit = {
    val store = Files.getFileStore(path.getParent)
    val posix = store.supportsFileAttributeView(classOf[PosixFileAttributeView])
    val attribute: FileAttribute[?] = if (posix) {
      PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
    } else if (store.supportsFileAttributeView(classOf[AclFileAttributeView])) {
      val owner = path.getFileSystem.getUserPrincipalLookupService
        .lookupPrincipalByName(System.getProperty("user.name"))
      val entries = Collections.singletonList(ownerAccess(owner))
      new FileAttribute[java.util.List[AclEntry]] {
        override def name(): String = "acl:acl"
        override def value(): java.util.List[AclEntry] = entries
      }
    } else {
      throw new IOException("Cannot restrict diagnostic-file access on this filesystem")
    }

    // CREATE_NEW refuses existing files and symbolic links. Keep the original handle open while
    // writing, rather than creating a path and then reopening it.
    val channel = Files.newByteChannel(path,
      EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), attribute)
    try {
      try {
        if (!posix) {
          val view = Files.getFileAttributeView(path, classOf[AclFileAttributeView], LinkOption.NOFOLLOW_LINKS)
          val owner = view.getOwner
          // Remove any ACL entries inherited from the temporary directory before writing data.
          view.setAcl(Collections.singletonList(ownerAccess(owner)))
          val entries = view.getAcl.iterator()
          while (entries.hasNext) {
            val entry = entries.next()
            if (entry.`type`() == AclEntryType.ALLOW && entry.principal() != owner) {
              throw new IOException("Cannot restrict diagnostic-file access to its owner")
            }
          }
        }
        val writer = Channels.newWriter(channel, StandardCharsets.UTF_8.newEncoder(), -1)
        try writer.write(content)
        finally writer.close()
      } finally channel.close()
    } catch {
      case NonFatal(error) =>
        try Files.deleteIfExists(path)
        catch { case NonFatal(cleanupError) => error.addSuppressed(cleanupError) }
        throw error
    }
  }

  private def ownerAccess(owner: java.nio.file.attribute.UserPrincipal): AclEntry =
    AclEntry.newBuilder()
      .setType(AclEntryType.ALLOW)
      .setPrincipal(owner)
      .setPermissions(EnumSet.allOf(classOf[AclEntryPermission]))
      .build()
}
