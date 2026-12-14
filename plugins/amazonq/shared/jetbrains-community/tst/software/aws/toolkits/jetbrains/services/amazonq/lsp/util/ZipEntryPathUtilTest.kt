// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.lsp.util

import com.intellij.openapi.util.SystemInfo
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import java.nio.file.Paths

class ZipEntryPathUtilTest {
    @TempDir
    lateinit var tempDir: Path

    private val root by lazy { tempDir.resolve("target") }

    @Test
    fun `keeps a nested entry under the destination`() {
        assertThat(resolveZipEntryUnderRoot(root, "sub/file.txt")).isEqualTo(root.resolve("sub/file.txt").normalize())
    }

    @Test
    fun `keeps a leading-slash entry under the destination`() {
        // Walking a zip file system from its root stringifies a top-level entry with a leading '/'.
        assertThat(resolveZipEntryUnderRoot(root, "/file4")).isEqualTo(root.resolve("file4").normalize())
    }

    @Test
    fun `keeps an absolute entry name under the destination`() {
        assertThat(resolveZipEntryUnderRoot(root, "/outside/file.txt")).isEqualTo(root.resolve("outside/file.txt").normalize())
    }

    @Test
    fun `resolves a relative destination to an absolute path under it`() {
        val relativeRoot = Paths.get("build", "tmp", "zsroot-relative")
        assertThat(resolveZipEntryUnderRoot(relativeRoot, "sub/file.txt"))
            .isEqualTo(relativeRoot.toAbsolutePath().normalize().resolve("sub/file.txt"))
        assertThatThrownBy { resolveZipEntryUnderRoot(relativeRoot, "../outside.txt") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `rejects a parent entry that resolves outside the destination`() {
        // Control: without the check, the same join resolves outside the destination.
        assertThat(Paths.get(root.toString(), "../outside.txt").normalize().startsWith(root.normalize())).isFalse()
        assertThatThrownBy { resolveZipEntryUnderRoot(root, "../outside.txt") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Zip entry '../outside.txt' resolves outside the extraction directory")
    }

    @ParameterizedTest
    @ValueSource(strings = ["../../../../../../outside/file.txt", "/../../outside/file.txt", "sub/../../outside.txt"])
    fun `rejects deep and leading-slash parent entries`(entryName: String) {
        assertThatThrownBy { resolveZipEntryUnderRoot(root, entryName) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("resolves outside the extraction directory")
    }

    @Test
    fun `rejects a sibling whose name shares the destination prefix`() {
        // `../target-sibling` sits next to `target`; a string-prefix check would accept it, a component-wise one does not.
        assertThatThrownBy { resolveZipEntryUnderRoot(root, "../target-sibling/x.txt") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("resolves outside the extraction directory")
    }

    @ParameterizedTest
    @ValueSource(strings = ["sources/..", ".", "/", ""])
    fun `rejects an entry that resolves to the destination itself`(entryName: String) {
        assertThatThrownBy { resolveZipEntryUnderRoot(root, entryName) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("resolves outside the extraction directory")
    }

    @Test
    fun `rejects a name that is not a valid path without attaching the cause`() {
        // No platform accepts NUL in a path, so Paths.get throws InvalidPathException for this name.
        val error = catchThrowable { resolveZipEntryUnderRoot(root, "a\u0000b.txt") }
        assertThat(error).isExactlyInstanceOf(IllegalArgumentException::class.java)
        assertThat(error).hasMessage("Zip entry 'ab.txt' is not a valid path")
        assertThat(error.cause).isNull()
    }

    @Test
    fun `removes control characters and line separators from the name in the message`() {
        val error = catchThrowable { resolveZipEntryUnderRoot(root, "a\u0000\nSECOND\r\u2028\u2029\u0085.txt") }
        assertThat(error).hasMessage("Zip entry 'aSECOND.txt' is not a valid path")
    }

    @Test
    fun `truncates the name in the message to its first 100 characters before removing characters`() {
        // Windows rejects the line break as an invalid path; other platforms reject the entry for resolving outside
        // the destination. Both messages carry the same truncated, cleaned name.
        val entryName = "../a\nSECOND\u2028" + "x".repeat(500)
        val error = catchThrowable { resolveZipEntryUnderRoot(root, entryName) }
        assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(error.message)
            .contains("'../aSECOND${"x".repeat(88)}'")
            .doesNotContain("\n")
            .doesNotContain("\u2028")
            .doesNotContain("x".repeat(89))
    }

    @ParameterizedTest
    @ValueSource(strings = ["/..\\outside.txt", "..\\outside.txt"])
    fun `applies the platform meaning of a backslash`(entryName: String) {
        if (SystemInfo.isWindows) {
            // `\` separates segments on Windows, so the `..` segment leaves the destination.
            assertThatThrownBy { resolveZipEntryUnderRoot(root, entryName) }
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("resolves outside the extraction directory")
        } else {
            // Elsewhere `\` is part of the file name, so the entry stays in the destination.
            assertThat(resolveZipEntryUnderRoot(root, entryName)).isEqualTo(root.resolve("..\\outside.txt"))
        }
    }
}
