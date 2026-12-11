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
import software.amazon.q.core.utils.exists
import software.amazon.q.core.utils.hasPosixFilePermissions
import java.io.FileNotFoundException
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries

// Longest prefix of a zip entry name that resolveZipEntryUnderRoot puts in an exception message.
private const val MAX_REPORTED_ENTRY_NAME_LENGTH = 100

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
 * Returns [entryName] joined onto the absolute path of [destDir] and normalized. Throws [LspException] with
 * UNZIP_ENTRY_OUTSIDE_DESTINATION when the result is not under [destDir], or when [entryName] is not a valid path on
 * this platform (for example `/C:/x` on Windows). A leading '/', which is how a walked top-level entry stringifies,
 * stays under [destDir].
 * On current runtimes the JDK zip file system already rejects entry names with `.` or `..` elements when it opens
 * the archive, and extractZipFile reports that as UNZIP_FAILED.
 */
internal fun resolveZipEntryUnderRoot(destDir: Path, entryName: String): Path {
    val root = destDir.toAbsolutePath().normalize()
    // entryName comes from the archive, and the exception message reaches the IDE log, so the message carries a
    // truncated copy without control characters or line separators.
    val safeName = entryName.take(MAX_REPORTED_ENTRY_NAME_LENGTH).filter { !it.isISOControl() && it != '\u2028' && it != '\u2029' }
    val destPath = try {
        Paths.get(root.toString(), entryName).normalize()
    } catch (e: InvalidPathException) {
        // The InvalidPathException message repeats the raw name, so it is not attached as the cause.
        throw LspException(
            "Zip entry '$safeName' is not a valid path",
            LspException.ErrorCode.UNZIP_ENTRY_OUTSIDE_DESTINATION,
        )
    }
    if (!destPath.startsWith(root)) {
        throw LspException(
            "Zip entry '$safeName' resolves outside the extraction directory",
            LspException.ErrorCode.UNZIP_ENTRY_OUTSIDE_DESTINATION,
        )
    }
    return destPath
}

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
                        val destPath = resolveZipEntryUnderRoot(destDir, zipEntry.toString())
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
