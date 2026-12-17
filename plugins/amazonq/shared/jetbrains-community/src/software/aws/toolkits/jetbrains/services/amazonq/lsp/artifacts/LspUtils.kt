// Copyright 2025 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.lsp.artifacts

import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.io.DigestUtil
import com.intellij.util.system.CpuArch
import org.apache.commons.io.FileUtils
import org.slf4j.LoggerFactory
import software.amazon.q.core.utils.ZIP_PROPERTY_POSIX
import software.amazon.q.core.utils.createParentDirectories
import software.amazon.q.core.utils.exists
import software.amazon.q.core.utils.hasPosixFilePermissions
import software.amazon.q.core.utils.warn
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

private val logger = LoggerFactory.getLogger("software.aws.toolkits.jetbrains.services.amazonq.lsp.artifacts.LspUtils")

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

/** Result of [extractedZipEntriesState]. */
enum class ExtractedFilesState {
    /** Every file entry of the archive is extracted to a regular file with the same bytes. */
    MATCH,

    /** The archive was read, and at least one extracted file is missing, is not a regular file, or has different bytes. */
    MISMATCH,

    /** The comparison threw, for example because the archive could not be opened or read. */
    UNREADABLE,
}

/**
 * Compares the file entries of the zip at [zipFilePath] with the files extracted from it under [destDir]. Returns
 * [ExtractedFilesState.MATCH] when every file entry was extracted to a regular file (not a symbolic link) with the same
 * bytes as the entry, and [ExtractedFilesState.MISMATCH] when an extracted file is missing, is not a regular file, or
 * its bytes differ. Returns [ExtractedFilesState.UNREADABLE], and logs a warning, when the comparison throws, for
 * example because the archive cannot be opened or read; the caller decides what to do then. An archive that matches
 * its manifest hash does not imply that the files extracted from it still match it. Files under [destDir] that are not
 * entries of the zip are not checked. Reads only; writes nothing.
 */
fun extractedZipEntriesState(zipFilePath: Path, destDir: Path): ExtractedFilesState = try {
    FileSystems.newFileSystem(URI("jar:${zipFilePath.toUri()}"), emptyMap<String, Any>()).use { zipfs ->
        Files.walk(zipfs.getPath("/")).use { paths ->
            val allMatch = paths
                .filter { !it.isDirectory() }
                .allMatch { zipEntry ->
                    val destPath = resolveZipEntryUnderRoot(destDir, zipEntry.toString())
                    Files.isRegularFile(destPath, LinkOption.NOFOLLOW_LINKS) && Files.mismatch(zipEntry, destPath) == -1L
                }
            if (allMatch) ExtractedFilesState.MATCH else ExtractedFilesState.MISMATCH
        }
    }
} catch (e: Exception) {
    logger.warn(e) { "Could not compare the files extracted from $zipFilePath under $destDir with its entries" }
    ExtractedFilesState.UNREADABLE
}
