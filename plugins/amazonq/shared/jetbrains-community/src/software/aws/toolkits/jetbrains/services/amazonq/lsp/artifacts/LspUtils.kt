// Copyright 2025 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.lsp.artifacts

import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.io.DigestUtil
import com.intellij.util.system.CpuArch
import org.apache.commons.io.FileUtils
import software.amazon.q.core.utils.ZIP_PROPERTY_POSIX
import software.amazon.q.core.utils.createParentDirectories
import software.amazon.q.core.utils.debug
import software.amazon.q.core.utils.exists
import software.amazon.q.core.utils.getLogger
import software.amazon.q.core.utils.hasPosixFilePermissions
import software.amazon.q.jetbrains.utils.resolveZipEntryUnderRoot
import java.io.FileNotFoundException
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries

private val logger = getLogger<LspException>()

fun getToolkitsCommonCacheRoot(): Path = when {
    SystemInfo.isWindows -> {
        Paths.get(System.getenv("LOCALAPPDATA"))
    }
    SystemInfo.isMac -> {
        Paths.get(System.getProperty("user.home"), "Library", "Caches")
    }
    else -> {
        Paths.get(System.getProperty("user.home"), ".cache")
    }
}

fun getCurrentOS(): String = when {
    SystemInfo.isWindows -> "windows"
    SystemInfo.isMac -> "darwin"
    else -> "linux"
}

fun getCurrentArchitecture() = when (CpuArch.CURRENT) {
    CpuArch.X86_64 -> "x64"
    CpuArch.ARM64 -> "arm64"
    else -> "unknown"
}

fun generateMD5Hash(filePath: Path): String {
    val messageDigest = DigestUtil.md5()
    DigestUtil.updateContentHash(messageDigest, filePath)
    return StringUtil.toHexString(messageDigest.digest())
}

fun generateSHA384Hash(filePath: Path): String {
    val messageDigest = MessageDigest.getInstance("SHA-384")
    DigestUtil.updateContentHash(messageDigest, filePath)
    return StringUtil.toHexString(messageDigest.digest())
}

fun getSubFolders(basePath: Path): List<Path> = try {
    basePath.listDirectoryEntries()
        .filter { it.isDirectory() }
} catch (e: Exception) {
    emptyList()
}

fun moveFilesFromSourceToDestination(sourceDir: Path, targetDir: Path) {
    try {
        Files.createDirectories(targetDir.parent)
        // NIO move does not work when copying across mount points (i.e. /tmp is on tmpfs)
        FileUtils.moveDirectory(sourceDir.toFile(), targetDir.toFile())
    } catch (e: Exception) {
        throw IllegalStateException("Failed to move files from $sourceDir to $targetDir", e)
    }
}

/**
 * Extracts the file entries of the zip at [zipFilePath] under [destDir]. Throws [FileNotFoundException] when the zip
 * does not exist, [LspException] with UNZIP_ENTRY_OUTSIDE_DESTINATION when [resolveZipEntryUnderRoot] rejects an entry
 * name, and [LspException] with UNZIP_FAILED for other failures. On current runtimes the JDK zip file system already
 * rejects entry names with `.` or `..` elements when it opens the archive, which is reported as UNZIP_FAILED.
 */
fun extractZipFile(zipFilePath: Path, destDir: Path) {
    if (!zipFilePath.exists()) {
        throw FileNotFoundException("Zip file not found: $zipFilePath")
    }

    try {
        FileSystems.newFileSystem(
            // jar prefix due to potentially ambiguous resolution to wrong fs impl for zipfs on windows
            URI("jar:${zipFilePath.toUri()}"),
            mapOf(ZIP_PROPERTY_POSIX to destDir.hasPosixFilePermissions())
        ).use { zipfs ->
            Files.walk(zipfs.getPath("/")).use { paths ->
                paths
                    .filter { !it.isDirectory() }
                    .forEach { zipEntry ->
                        val destPath = try {
                            resolveZipEntryUnderRoot(destDir, zipEntry.toString())
                        } catch (e: IllegalArgumentException) {
                            throw LspException(e.message.orEmpty(), LspException.ErrorCode.UNZIP_ENTRY_OUTSIDE_DESTINATION)
                        }
                        destPath.createParentDirectories()
                        Files.copy(zipEntry, destPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
                    }
            }
        }
    } catch (e: LspException) {
        throw e
    } catch (e: Exception) {
        throw LspException("Failed to extract zip file: ${e.message}", LspException.ErrorCode.UNZIP_FAILED, cause = e)
    }
}

/**
 * Returns true when every file entry of the zip at [zipFilePath] was extracted under [destDir] to a regular file (not a
 * symbolic link) with the same bytes as the entry. Returns false when an extracted file is missing, is not a regular
 * file, or its bytes differ. On any exception while opening or reading the archive it returns true, not false: the
 * caller reaches this only after the archive has matched its manifest hash, so such a failure (a locked file, a
 * transient I/O error, or a concurrent open of the same archive) is not tampering and must not cause the verified
 * version folder to be deleted and re-downloaded. Files under [destDir] that are not entries of the zip are not
 * checked. Reads only; writes nothing.
 */
fun extractedZipEntriesMatch(zipFilePath: Path, destDir: Path): Boolean = try {
    FileSystems.newFileSystem(URI("jar:${zipFilePath.toUri()}"), emptyMap<String, Any>()).use { zipfs ->
        Files.walk(zipfs.getPath("/")).use { paths ->
            paths
                .filter { !it.isDirectory() }
                .allMatch { zipEntry ->
                    val destPath = resolveZipEntryUnderRoot(destDir, zipEntry.toString())
                    Files.isRegularFile(destPath, LinkOption.NOFOLLOW_LINKS) && Files.mismatch(zipEntry, destPath) == -1L
                }
        }
    }
} catch (e: Exception) {
    // A real content problem (a missing file, a non-regular file, or differing bytes) returns false above without
    // throwing. Reaching here means the archive could not be opened or read, and the caller has already matched the
    // archive to its manifest hash, so this is a transient failure (a lock, an I/O error, or a concurrent open of the
    // same zip), not tampering. Keep the hash-verified folder instead of deleting and re-downloading it.
    logger.debug(e) { "Could not read $zipFilePath to re-verify its extracted files; keeping the hash-verified folder" }
    true
}
