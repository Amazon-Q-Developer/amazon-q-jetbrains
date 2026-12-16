// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.gradle

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.gradle.api.GradleException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class FileHashUtilsTest {
    // published SHA-384 test vectors (FIPS 180-2)
    private val abcSha384 = "cb00753f45a35e8bb5a03d699ac65007272c32ab0eded1631a8b605a43ff5bed8086072ba1e7cc2358baeca134c825a7"
    private val millionASha384 = "9d0e1809716474cb086e834e310a4a1ced149e9c00f248527972cec5704c2a5b07b8b3dc38ecc4ebae97ddd87f3d8985"

    private fun File.zipWith(content: String) = resolve("servers.zip").apply { writeText(content) }

    @Test
    fun `passes and keeps the file when the hash matches`(@TempDir tempDir: File) {
        val file = tempDir.zipWith("abc")

        verifySha384(file, listOf("sha384:$abcSha384"))

        assertThat(file).exists()
    }

    @Test
    fun `passes for a file larger than the read buffer`(@TempDir tempDir: File) {
        val file = tempDir.zipWith("a".repeat(1_000_000))

        verifySha384(file, listOf("sha384:$millionASha384"))

        assertThat(file).exists()
    }

    @Test
    fun `compares the hash without regard to case`(@TempDir tempDir: File) {
        val file = tempDir.zipWith("abc")

        verifySha384(file, listOf("SHA384:${abcSha384.uppercase()}"))

        assertThat(file).exists()
    }

    @Test
    fun `uses the sha384 entry when other algorithms are listed first`(@TempDir tempDir: File) {
        val file = tempDir.zipWith("abc")

        verifySha384(file, listOf("sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "sha384:$abcSha384"))

        assertThat(file).exists()
    }

    @Test
    fun `fails with file name, expected and actual values and deletes the file when the hash differs`(@TempDir tempDir: File) {
        val file = tempDir.zipWith("abc")

        assertThatThrownBy { verifySha384(file, listOf("sha384:$millionASha384")) }
            .isInstanceOf(GradleException::class.java)
            .hasMessageContaining("servers.zip")
            .hasMessageContaining("expected sha384:$millionASha384")
            .hasMessageContaining("actual sha384:$abcSha384")
            .hasMessageContaining("Deleted")
        assertThat(file).doesNotExist()
    }

    @Test
    fun `fails and keeps the file when no hash is listed`(@TempDir tempDir: File) {
        val file = tempDir.zipWith("abc")

        assertThatThrownBy { verifySha384(file, emptyList()) }
            .isInstanceOf(GradleException::class.java)
            .hasMessageContaining("No sha384 hash for servers.zip")
            .hasMessageContaining("actual sha384:$abcSha384")
        assertThat(file).exists()
    }

    @Test
    fun `fails when only other algorithms are listed`(@TempDir tempDir: File) {
        val file = tempDir.zipWith("abc")

        assertThatThrownBy { verifySha384(file, listOf("sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")) }
            .isInstanceOf(GradleException::class.java)
            .hasMessageContaining("No sha384 hash for servers.zip")
        assertThat(file).exists()
    }

    @Test
    fun `hashesByFileName maps the last segment of each URL to its hashes`() {
        val hashes = hashesByFileName(
            listOf(
                "https://example.com/flare/1.0/servers.zip" to listOf("sha384:$abcSha384"),
                "https://example.com/flare/1.0/server.js" to listOf("sha384:$millionASha384"),
            )
        )

        assertThat(hashes).containsExactlyInAnyOrderEntriesOf(
            mapOf("servers.zip" to listOf("sha384:$abcSha384"), "server.js" to listOf("sha384:$millionASha384"))
        )
    }

    @Test
    fun `hashesByFileName fails when two URLs end in the same file name`() {
        assertThatThrownBy {
            hashesByFileName(
                listOf(
                    "https://example.com/a/servers.zip" to listOf("sha384:$abcSha384"),
                    "https://example.com/b/servers.zip" to listOf("sha384:$millionASha384"),
                )
            )
        }
            .isInstanceOf(GradleException::class.java)
            .hasMessageContaining("servers.zip")
    }

    @Test
    fun `verifySha384ByFileName checks a listed file that is not a zip`(@TempDir tempDir: File) {
        val zip = tempDir.zipWith("abc")
        val script = tempDir.resolve("server.js").apply { writeText("abc") }

        assertThatThrownBy {
            verifySha384ByFileName(
                listOf(zip, script),
                mapOf("servers.zip" to listOf("sha384:$abcSha384"), "server.js" to listOf("sha384:$millionASha384"))
            )
        }
            .isInstanceOf(GradleException::class.java)
            .hasMessageContaining("Hash mismatch for server.js")
        assertThat(script).doesNotExist()
    }

    @Test
    fun `verifySha384ByFileName passes when every listed file matches`(@TempDir tempDir: File) {
        val zip = tempDir.zipWith("abc")
        val script = tempDir.resolve("server.js").apply { writeText("abc") }

        verifySha384ByFileName(
            listOf(zip, script),
            mapOf("servers.zip" to listOf("sha384:$abcSha384"), "server.js" to listOf("sha384:$abcSha384"))
        )

        assertThat(zip).exists()
        assertThat(script).exists()
    }

    @Test
    fun `verifySha384ByFileName fails when a listed file was not downloaded`(@TempDir tempDir: File) {
        val zip = tempDir.zipWith("abc")

        assertThatThrownBy {
            verifySha384ByFileName(
                listOf(zip),
                mapOf("servers.zip" to listOf("sha384:$abcSha384"), "clients.zip" to listOf("sha384:$abcSha384"))
            )
        }
            .isInstanceOf(GradleException::class.java)
            .hasMessageContaining("No downloaded file is named clients.zip")
    }

    @Test
    fun `verifySha384ByFileName does not check a file that is not listed`(@TempDir tempDir: File) {
        val zip = tempDir.zipWith("abc")
        val licenses = tempDir.resolve("THIRD_PARTY_LICENSES").apply { writeText("text without a hash") }

        verifySha384ByFileName(listOf(zip, licenses), mapOf("servers.zip" to listOf("sha384:$abcSha384")))

        assertThat(licenses).exists()
    }
}
