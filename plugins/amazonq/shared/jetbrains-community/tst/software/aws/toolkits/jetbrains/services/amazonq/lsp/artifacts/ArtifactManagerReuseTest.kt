// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.lsp.artifacts

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.text.SemVer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import software.amazon.q.core.utils.putNextEntry
import software.aws.toolkits.jetbrains.services.amazonq.lsp.artifacts.ArtifactManager.SupportedManifestVersionRange
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class ArtifactManagerReuseTest : BasePlatformTestCase() {
    private lateinit var tempDir: Path
    private lateinit var manifestFetcher: ManifestFetcher
    private lateinit var artifactManager: ArtifactManager

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("artifact-reuse-test")
        manifestFetcher = mockk()
        artifactManager = ArtifactManager(manifestFetcher, ArtifactHelper(tempDir, 3))
    }

    override fun tearDown() {
        try {
            tempDir.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    fun testFetchArtifactReturnsTheCheckedVersionWhenAHigherLocalVersionIsNotInTheManifest() = runTest {
        val checkedFolder = createManifestVersionFolder("1.0.0")
        tempDir.resolve("1.9.9").createDirectories()

        assertThat(artifactManager.fetchArtifact(project)).isEqualTo(checkedFolder)
    }

    fun testFetchArtifactKeepsTheCheckedVersionWhenTwoHigherLocalVersionsExist() = runTest {
        val checkedFolder = createManifestVersionFolder("1.0.0")
        tempDir.resolve("1.9.9").createDirectories()
        tempDir.resolve("1.9.8").createDirectories()

        val result = artifactManager.fetchArtifact(project)

        assertThat(checkedFolder.resolve(SERVER_FILE)).exists()
        assertThat(result).isEqualTo(checkedFolder)
    }

    fun testFetchArtifactDownloadsWhenNoLocalFolderMatchesTheCheckedVersion() = runTest {
        createManifestVersionFolder("1.0.0")
        val downloadedFolder = tempDir.resolve("downloaded")
        val artifactHelper = spyk(ArtifactHelper(tempDir, 3))
        every { artifactHelper.getAllLocalLspArtifactsWithinManifestRange(any()) } returns listOf(tempDir.resolve("1.9.9") to SemVer("1.9.9", 1, 9, 9))
        coEvery { artifactHelper.tryDownloadLspArtifacts(any(), any(), any()) } returns downloadedFolder

        assertThat(ArtifactManager(manifestFetcher, artifactHelper).fetchArtifact(project)).isEqualTo(downloadedFolder)
        coVerify(exactly = 1) { artifactHelper.tryDownloadLspArtifacts(any(), any(), any()) }
    }

    fun testFetchArtifactRepairsADifferingExtractedFileAndReusesTheCheckedFolder() = runTest {
        val checkedFolder = createManifestVersionFolder("1.0.0")
        checkedFolder.resolve(EXTRACTED_FILE).writeText("changed")
        val downloadedFolder = tempDir.resolve("downloaded")
        val artifactHelper = spyk(ArtifactHelper(tempDir, 3))
        coEvery { artifactHelper.tryDownloadLspArtifacts(any(), any(), any()) } returns downloadedFolder

        assertThat(ArtifactManager(manifestFetcher, artifactHelper).fetchArtifact(project)).isEqualTo(checkedFolder)
        coVerify(exactly = 0) { artifactHelper.tryDownloadLspArtifacts(any(), any(), any()) }
        assertThat(checkedFolder.resolve(EXTRACTED_FILE)).hasContent("server")
    }

    fun testDeleteOlderLspArtifactsDoesNotDeleteTheKeptFolderOutsideTheNewestTwo() {
        val kept = tempDir.resolve("1.0.0").createDirectories()
        val older = tempDir.resolve("1.0.1").createDirectories()
        val newest = listOf("1.9.8", "1.9.9").map { tempDir.resolve(it).createDirectories() }

        ArtifactHelper(tempDir, 3).deleteOlderLspArtifacts(SUPPORTED_RANGE, keep = kept)

        assertThat(kept).exists()
        assertThat(older).doesNotExist()
        newest.forEach { assertThat(it).exists() }
    }

    fun testDeleteOlderLspArtifactsWithTheKeptFolderAmongTheNewestTwoDeletesTheOlderFolders() {
        val older = listOf("1.0.0", "1.0.1").map { tempDir.resolve(it).createDirectories() }
        val newest = listOf("1.9.8", "1.9.9").map { tempDir.resolve(it).createDirectories() }

        ArtifactHelper(tempDir, 3).deleteOlderLspArtifacts(SUPPORTED_RANGE, keep = newest.last())

        older.forEach { assertThat(it).doesNotExist() }
        newest.forEach { assertThat(it).exists() }
    }

    // Creates the local folder for version with an archive that matches the manifest hash and the file extracted from it,
    // and serves a manifest that lists only that version.
    private fun createManifestVersionFolder(version: String): Path {
        val folder = tempDir.resolve(version).createDirectories()
        val file = folder.resolve(SERVER_FILE)
        ZipOutputStream(Files.newOutputStream(file)).use { zip -> zip.putNextEntry(EXTRACTED_FILE, "server".byteInputStream()) }
        extractZipFile(file, folder)
        val target = VersionTarget(
            platform = getCurrentOS(),
            arch = getCurrentArchitecture(),
            contents = listOf(TargetContent(filename = SERVER_FILE, hashes = listOf("sha384:${generateSHA384Hash(file)}"))),
        )
        every { manifestFetcher.fetch() } returns Manifest(versions = listOf(Version(serverVersion = version, isDelisted = false, targets = listOf(target))))
        return folder
    }

    companion object {
        private const val SERVER_FILE = "servers.zip"
        private const val EXTRACTED_FILE = "aws-lsp-codewhisperer.js"
        private val SUPPORTED_RANGE = SupportedManifestVersionRange(
            startVersion = SemVer("1.0.0", 1, 0, 0),
            endVersion = SemVer("2.0.0", 2, 0, 0)
        )
    }
}
