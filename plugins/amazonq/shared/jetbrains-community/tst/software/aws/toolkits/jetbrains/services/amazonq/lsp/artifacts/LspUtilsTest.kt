// Copyright 2025 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.lsp.artifacts

import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.utils.io.createDirectory
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import software.amazon.q.core.utils.ZIP_PROPERTY_POSIX
import software.amazon.q.core.utils.hasPosixFilePermissions
import software.amazon.q.core.utils.putNextEntry
import software.amazon.q.core.utils.test.assertPosixPermissions
import software.amazon.q.core.utils.writeText
import software.amazon.q.jetbrains.utils.resolveZipEntryUnderRoot
import software.amazon.q.jetbrains.utils.satisfiesKt
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipOutputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.setPosixFilePermissions

class LspUtilsTest {
    @Test
    fun `extractZipFile works`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("source").also { it.createDirectory() }
        val target = tempDir.resolve("target").also { it.createDirectory() }

        source.resolve("file1").writeText("contents1")
        source.resolve("file2").writeText("contents2")
        source.resolve("file3").writeText("contents3")

        val sourceZip = tempDir.resolve("source.zip")
        ZipOutputStream(Files.newOutputStream(sourceZip)).use { zip ->
            Files.walk(source).use { paths ->
                paths
                    .filter { it.isRegularFile() }
                    .forEach {
                        zip.putNextEntry(source.relativize(it).toString(), it)
                    }
                val precedingSlashFile = source.resolve("file4").also { it.writeText("contents4") }
                zip.putNextEntry("/${source.relativize(precedingSlashFile)}", precedingSlashFile)
            }
        }

        extractZipFile(sourceZip, target)

        assertThat(target).satisfiesKt {
            val files = Files.list(it).use { stream -> stream.toList() }
            assertThat(files.size).isEqualTo(4)
            assertThat(target.resolve("file1")).hasContent("contents1")
            assertThat(target.resolve("file2")).hasContent("contents2")
            assertThat(target.resolve("file3")).hasContent("contents3")
            assertThat(target.resolve("file4")).hasContent("contents4")
        }
    }

    @Test
    fun `extractZipFile respects posix`(@TempDir tempDir: Path) {
        assumeTrue(tempDir.hasPosixFilePermissions())

        val source = tempDir.resolve("source").also { it.createDirectory() }
        val target = tempDir.resolve("target").also { it.createDirectory() }

        source.resolve("regularFile").also {
            it.writeText("contents1")
            it.setPosixFilePermissions(PosixFilePermissions.fromString("rw-r--r--"))
        }
        source.resolve("executableFile").also {
            it.writeText("contents2")
            it.setPosixFilePermissions(PosixFilePermissions.fromString("rwxr-xr-x"))
        }

        val sourceZip = tempDir.resolve("source.zip")
        FileSystems.newFileSystem(
            sourceZip,
            mapOf(
                "create" to true,
                ZIP_PROPERTY_POSIX to true,
            )
        ).use { zipfs ->
            Files.walk(source).use { paths ->
                paths
                    .filter { it.isRegularFile() }
                    .forEach { file ->
                        Files.copy(file, zipfs.getPath("/").resolve(source.relativize(file).toString()), StandardCopyOption.COPY_ATTRIBUTES)
                    }
            }
        }

        extractZipFile(sourceZip, target)

        assertThat(target).satisfiesKt {
            val files = Files.list(it).use { stream -> stream.toList() }
            assertThat(files.size).isEqualTo(2)
            assertPosixPermissions(target.resolve("regularFile"), "rw-r--r--")
            assertPosixPermissions(target.resolve("executableFile"), "rwxr-xr-x")
        }
    }

    @Test
    fun `extractZipFile aborts on an entry that resolves outside the destination and writes nothing outside it`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("source").also { it.createDirectory() }
        val target = tempDir.resolve("target").also { it.createDirectory() }
        source.resolve("good.txt").writeText("good")

        val sourceZip = tempDir.resolve("source.zip")
        ZipOutputStream(Files.newOutputStream(sourceZip)).use { zip ->
            zip.putNextEntry("good.txt", source.resolve("good.txt"))
            // An entry name that resolves outside the extraction directory.
            zip.putNextEntry("../outside.txt", source.resolve("good.txt"))
        }

        // Extraction aborts rather than writing outside the target. On current runtimes the JDK zip
        // filesystem rejects the `..` entry name itself (resolveZipEntryUnderRoot is the containment check
        // for the entry shapes and older runtimes where zipfs does not); either way nothing is written outside the target.
        // `tempDir` is the target's parent, i.e. where `../outside.txt` would land.
        assertThatThrownBy { extractZipFile(sourceZip, target) }
            .isInstanceOf(LspException::class.java)
        assertThat(tempDir.resolve("outside.txt")).doesNotExist()
    }

    @Test
    fun `extractZipFile passes on the containment error code for an entry name that is not a valid path`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("source").also { it.createDirectory() }
        val target = tempDir.resolve("target").also { it.createDirectory() }
        source.resolve("good.txt").writeText("good")

        val sourceZip = tempDir.resolve("source.zip")
        ZipOutputStream(Files.newOutputStream(sourceZip)).use { zip ->
            zip.putNextEntry("a\u0000b.txt", source.resolve("good.txt"))
        }

        // The zip file system walks this name on every platform, so the containment check is what rejects it, and
        // extractZipFile must report that rejection with its own error code instead of wrapping it as UNZIP_FAILED.
        val error = catchThrowable { extractZipFile(sourceZip, target) }
        assertThat(error).isInstanceOf(LspException::class.java)
        assertThat(error.toString()).isEqualTo("LSP Error [UNZIP_ENTRY_OUTSIDE_DESTINATION]: Zip entry '/ab.txt' is not a valid path")
    }

    @Test
    fun `extractZipFile reports an entry that resolves outside the destination with the containment error code`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("source").also { it.createDirectory() }
        val target = tempDir.resolve("target").also { it.createDirectory() }
        source.resolve("good.txt").writeText("good")

        val sourceZip = tempDir.resolve("source.zip")
        ZipOutputStream(Files.newOutputStream(sourceZip)).use { zip ->
            zip.putNextEntry("good.txt", source.resolve("good.txt"))
        }

        // On current runtimes the zip file system rejects `..` names when it opens the archive, so the shared check
        // is stubbed to reject this entry the way it rejects a name outside the destination.
        mockkStatic(::resolveZipEntryUnderRoot)
        try {
            every { resolveZipEntryUnderRoot(any(), any()) } throws
                IllegalArgumentException("Zip entry '/good.txt' resolves outside the extraction directory")

            val error = catchThrowable { extractZipFile(sourceZip, target) }
            assertThat(error).isInstanceOf(LspException::class.java)
            assertThat(error.toString())
                .isEqualTo("LSP Error [UNZIP_ENTRY_OUTSIDE_DESTINATION]: Zip entry '/good.txt' resolves outside the extraction directory")
        } finally {
            unmockkStatic(::resolveZipEntryUnderRoot)
        }
        assertThat(target.resolve("good.txt")).doesNotExist()
    }

    @Test
    fun `extractZipFile keeps a backslash entry name inside the destination`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("source").also { it.createDirectory() }
        val target = tempDir.resolve("target").also { it.createDirectory() }
        source.resolve("good.txt").writeText("good")

        val sourceZip = tempDir.resolve("source.zip")
        ZipOutputStream(Files.newOutputStream(sourceZip)).use { zip ->
            zip.putNextEntry("good.txt", source.resolve("good.txt"))
            zip.putNextEntry("..\\outside.txt", source.resolve("good.txt"))
        }

        if (SystemInfo.isWindows) {
            // The zip file system accepts this name, so the containment check is what stops the extraction.
            // extractZipFile must report the check's message with its own error code.
            assertThatThrownBy { extractZipFile(sourceZip, target) }
                .isInstanceOf(LspException::class.java)
                .hasMessageContaining("resolves outside the extraction directory")
                .hasToString("LSP Error [UNZIP_ENTRY_OUTSIDE_DESTINATION]: Zip entry '/..\\outside.txt' resolves outside the extraction directory")
        } else {
            extractZipFile(sourceZip, target)
            assertThat(target.resolve("..\\outside.txt")).hasContent("good")
        }
        assertThat(tempDir.resolve("outside.txt")).doesNotExist()
    }

    @Test
    fun `extractedZipEntriesMatch is true for the files extractZipFile wrote and ignores other files`(@TempDir tempDir: Path) {
        val (sourceZip, target) = extractedTwoFileZip(tempDir)
        target.resolve("other.txt").writeText("not from the zip")

        assertThat(extractedZipEntriesMatch(sourceZip, target)).isTrue()
    }

    @Test
    fun `extractedZipEntriesMatch is false when an extracted file differs from its entry`(@TempDir tempDir: Path) {
        val (sourceZip, target) = extractedTwoFileZip(tempDir)
        target.resolve("dir/file2").writeText("contents2 changed")

        assertThat(extractedZipEntriesMatch(sourceZip, target)).isFalse()
    }

    @Test
    fun `extractedZipEntriesMatch is false when an extracted file is missing`(@TempDir tempDir: Path) {
        val (sourceZip, target) = extractedTwoFileZip(tempDir)
        Files.delete(target.resolve("file1"))

        assertThat(extractedZipEntriesMatch(sourceZip, target)).isFalse()
    }

    @Test
    fun `extractedZipEntriesMatch is false when an extracted file is replaced by a symbolic link to the same bytes`(@TempDir tempDir: Path) {
        val (sourceZip, target) = extractedTwoFileZip(tempDir)
        val sameBytes = tempDir.resolve("same-bytes").also { it.writeText("contents1") }
        Files.delete(target.resolve("file1"))
        try {
            Files.createSymbolicLink(target.resolve("file1"), sameBytes)
        } catch (e: Exception) {
            assumeTrue(false, "symbolic links cannot be created here: $e")
        }

        assertThat(extractedZipEntriesMatch(sourceZip, target)).isFalse()
    }

    @Test
    fun `extractedZipEntriesMatch returns true when the archive cannot be read, so a read failure does not delete the folder`(@TempDir tempDir: Path) {
        // The caller verifies the archive against its manifest hash before this runs, so a failure to open it (here a
        // file that is not a zip; in production a transient lock or I/O error) is not tampering and must not be reported
        // as a content mismatch, which would delete the verified folder and force a re-download.
        val unreadableArchive = tempDir.resolve("source.zip").also { it.writeText("not a zip") }
        val target = tempDir.resolve("target").also { it.createDirectory() }

        assertThat(extractedZipEntriesMatch(unreadableArchive, target)).isTrue()
    }

    // Writes a zip with a top-level and a nested file, extracts it with extractZipFile, and returns the zip and the target.
    private fun extractedTwoFileZip(tempDir: Path): Pair<Path, Path> {
        val target = tempDir.resolve("target").also { it.createDirectory() }
        val sourceZip = tempDir.resolve("source.zip")
        ZipOutputStream(Files.newOutputStream(sourceZip)).use { zip ->
            zip.putNextEntry("file1", "contents1".byteInputStream())
            zip.putNextEntry("dir/file2", "contents2".byteInputStream())
        }
        extractZipFile(sourceZip, target)
        return sourceZip to target
    }
}
