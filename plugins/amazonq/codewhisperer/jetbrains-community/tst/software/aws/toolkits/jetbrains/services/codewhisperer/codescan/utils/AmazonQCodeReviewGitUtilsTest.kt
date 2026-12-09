// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.codescan.utils

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.ApplicationRule
import org.assertj.core.api.Assertions.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import java.io.File

class AmazonQCodeReviewGitUtilsTest {
    @Rule
    @JvmField
    val application = ApplicationRule()

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private lateinit var repo: File
    private lateinit var root: VirtualFile

    @Before
    fun setUp() {
        repo = tempFolder.newFolder("repo")
        root = mock<VirtualFile> {
            on { exists() } doReturn true
            on { path } doReturn repo.path
        }
        git("init", "--quiet")
        git("config", "user.name", "Test User")
        git("config", "user.email", "test@example.com")
        git("config", "commit.gpgsign", "false")
        // Git for Windows defaults to autocrlf=true, whose stderr warning makes runGitDiffHead return "".
        git("config", "core.autocrlf", "false")
    }

    @Test
    fun `new file with a regular name gives its diff`() {
        File(repo, "new.txt").writeText("new content\n")

        val diff = AmazonQCodeReviewGitUtils.runGitDiffHead(PROJECT, root, "new.txt", newFile = true)

        assertThat(diff).contains("+++ b/$PROJECT/new.txt", "+new content")
    }

    @Test
    fun `new file whose name starts with a dash gives its diff and is not read as an option`() {
        File(repo, "--output=out.txt").writeText("new content\n")

        val diff = AmazonQCodeReviewGitUtils.runGitDiffHead(PROJECT, root, "--output=out.txt", newFile = true)

        assertThat(diff).contains("+++ b/$PROJECT/--output=out.txt", "+new content")
        assertThat(File(repo, "out.txt")).doesNotExist()
    }

    @Test
    fun `tracked file with a regular name gives its diff`() {
        commitThenModify("tracked.txt")

        val diff = AmazonQCodeReviewGitUtils.runGitDiffHead(PROJECT, root, "tracked.txt")

        assertThat(diff).contains("--- a/$PROJECT/tracked.txt", "+++ b/$PROJECT/tracked.txt", "-old content", "+new content")
    }

    @Test
    fun `tracked file whose name starts with a dash gives its diff`() {
        commitThenModify("-tracked.txt")

        val diff = AmazonQCodeReviewGitUtils.runGitDiffHead(PROJECT, root, "-tracked.txt")

        assertThat(diff).contains("--- a/$PROJECT/-tracked.txt", "+++ b/$PROJECT/-tracked.txt", "-old content", "+new content")
    }

    private fun commitThenModify(name: String) {
        val file = File(repo, name)
        file.writeText("old content\n")
        git("add", "--", name)
        git("commit", "--quiet", "-m", "add $name")
        file.writeText("new content\n")
    }

    private fun git(vararg args: String) {
        val process = ProcessBuilder("git", *args).directory(repo).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertThat(process.waitFor()).withFailMessage("git %s failed: %s", args.joinToString(" "), output).isZero()
    }

    private companion object {
        const val PROJECT = "proj"
    }
}
