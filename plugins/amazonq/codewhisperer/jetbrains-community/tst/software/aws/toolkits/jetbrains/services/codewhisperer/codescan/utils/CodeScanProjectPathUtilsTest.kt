// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.codescan.utils

import com.intellij.openapi.vfs.VirtualFile
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.assertj.core.api.Assertions.assertThat
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.slf4j.Logger
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path

class CodeScanProjectPathUtilsTest {
    @Rule
    @JvmField
    val projectRoot = TemporaryFolder()

    private val projectName = "demo-project"

    private fun root() = projectRoot.root.toPath().toAbsolutePath().normalize()

    @Test
    fun `resolves a finding nested inside the project root`() {
        val resolved = resolveScanFindingFile(root().toString(), projectName, "$projectName/src/main/App.kt")

        val file = checkNotNull(resolved) { "The finding was not resolved" }
        // Path.startsWith / endsWith are component-wise and do not touch the filesystem.
        assertThat(file.startsWith(root())).isTrue()
        assertThat(file.endsWith(Path("src", "main", "App.kt"))).isTrue()
    }

    @Test
    fun `resolves a path that has no project-name prefix`() {
        // substringAfter returns the whole string when the project name is absent, so the finding
        // is still resolved relative to the project root.
        val resolved = resolveScanFindingFile(root().toString(), projectName, "src/App.kt")

        val file = checkNotNull(resolved) { "The finding was not resolved" }
        assertThat(file.startsWith(root())).isTrue()
    }

    @Test
    fun `keeps a path whose dot-dot segments stay inside the root`() {
        val resolved = resolveScanFindingFile(root().toString(), projectName, "$projectName/src/../src/App.kt")

        assertThat(resolved).isEqualTo(root().resolve(Path("src", "App.kt")))
    }

    @Test
    fun `rejects a path that resolves outside the root via dot-dot`() {
        val outsidePath = "$projectName/../../../outside/file.txt"

        // Without the root check, this path resolves outside the project root.
        val naive = Path(root().toString(), outsidePath.substringAfter(projectName)).toAbsolutePath().normalize()
        assertThat(naive.startsWith(root())).isFalse()

        // resolveScanFindingFile returns null for a path that resolves outside the root.
        assertThat(resolveScanFindingFile(root().toString(), projectName, outsidePath)).isNull()
    }

    @Test
    fun `rejects a sibling directory that shares the root name prefix`() {
        // "<root>/../<rootName>-sibling/file.txt" normalizes to a sibling of the root. A component-wise
        // containment check must reject it; a plain string-prefix check would wrongly accept it.
        val resolved = resolveScanFindingFile(
            root().toString(),
            projectName,
            "$projectName/../${projectRoot.root.name}-sibling/file.txt"
        )

        assertThat(resolved).isNull()
    }

    @Test
    fun `rejects a path that resolves to the root itself`() {
        val resolved = resolveScanFindingFile(root().toString(), projectName, projectName)

        assertThat(resolved).isNull()
    }

    // --- isRealPathInsideAny: follows "..", "." and symlinks ---

    @Test
    fun `isRealPathInsideAny accepts a real file inside a root`() {
        val proj = projectRoot.newFolder("project").toPath()
        val file = Files.createDirectories(proj.resolve("src")).resolve("App.kt")
        Files.writeString(file, "x")

        assertThat(isRealPathInsideAny(file.toString(), listOf(proj.toRealPath()))).isTrue()
    }

    @Test
    fun `isRealPathInsideAny accepts a file inside the second of two roots`() {
        val first = projectRoot.newFolder("first").toPath()
        val second = projectRoot.newFolder("second").toPath()
        val file = second.resolve("App.kt")
        Files.writeString(file, "x")

        assertThat(isRealPathInsideAny(file.toString(), listOf(first.toRealPath(), second.toRealPath()))).isTrue()
    }

    @Test
    fun `isRealPathInsideAny rejects a file outside every root`() {
        val proj = projectRoot.newFolder("project").toPath()
        val outsideFile = projectRoot.newFolder("outside").toPath().resolve("file.txt")
        Files.writeString(outsideFile, "x")

        assertThat(isRealPathInsideAny(outsideFile.toString(), listOf(proj.toRealPath()))).isFalse()
        assertThat(isRealPathInsideAny(outsideFile.toString(), emptyList())).isFalse()
    }

    @Test
    fun `isRealPathInsideAny rejects a dot-dot path that resolves outside the root`() {
        val proj = projectRoot.newFolder("project").toPath()
        val outside = projectRoot.newFolder("outside").toPath()
        Files.writeString(outside.resolve("file.txt"), "x")

        // proj/../outside/file.txt resolves to a real file outside the project root.
        val outsidePath = proj.resolve("..").resolve("outside").resolve("file.txt").toString()
        assertThat(isRealPathInsideAny(outsidePath, listOf(proj.toRealPath()))).isFalse()
    }

    @Test
    fun `isRealPathInsideAny accepts a link inside a root that points inside it`() {
        val proj = projectRoot.newFolder("project").toPath()
        val target = Files.createDirectories(proj.resolve("real")).resolve("target.txt")
        Files.writeString(target, "x")
        val link = createSymbolicLinkOrSkip(proj.resolve("good-link"), target)

        assertThat(isRealPathInsideAny(link.toString(), listOf(proj.toRealPath()))).isTrue()
    }

    @Test
    fun `isRealPathInsideAny rejects a link inside a root that points outside it`() {
        val proj = projectRoot.newFolder("project").toPath()
        val outsideFile = projectRoot.newFolder("outside").toPath().resolve("file.txt")
        Files.writeString(outsideFile, "x")
        val link = createSymbolicLinkOrSkip(proj.resolve("outside-link"), outsideFile)

        // The link is inside the project, but its real target is not.
        assertThat(isRealPathInsideAny(link.toString(), listOf(proj.toRealPath()))).isFalse()
    }

    @Test
    fun `isRealPathInsideAny rejects a path that does not exist`() {
        val proj = projectRoot.newFolder("project").toPath()

        assertThat(isRealPathInsideAny(proj.resolve("missing.txt").toString(), listOf(proj.toRealPath()))).isFalse()
    }

    @Test
    fun `isRealPathInsideAny rejects the root itself`() {
        val proj = projectRoot.newFolder("project").toPath()

        assertThat(isRealPathInsideAny(proj.toString(), listOf(proj.toRealPath()))).isFalse()
    }

    @Test
    fun `isRealPathInsideAny rejects a path that is not valid on this platform`() {
        val proj = projectRoot.newFolder("project").toPath()

        assertThat(isRealPathInsideAny("$proj/a\u0000b.txt", listOf(proj.toRealPath()))).isFalse()
    }

    // --- OutsideProjectIssueCounter: counts the issues whose file fails the project check ---

    @Test
    fun `OutsideProjectIssueCounter keeps a file in the project and counts nothing`() {
        val proj = projectRoot.newFolder("project").toPath()
        val inside = proj.resolve("App.kt").also { Files.writeString(it, "x") }
        val counter = OutsideProjectIssueCounter(listOf(proj.toRealPath()))

        assertThat(counter.isInsideRoots(virtualFileAt(inside))).isTrue()
        assertThat(counter.count).isZero()
    }

    @Test
    fun `OutsideProjectIssueCounter drops a file outside the project and counts its issues`() {
        val proj = projectRoot.newFolder("project").toPath()
        val outside = projectRoot.newFolder("outside").toPath().resolve("file.txt").also { Files.writeString(it, "x") }
        val counter = OutsideProjectIssueCounter(listOf(proj.toRealPath()))

        assertThat(counter.isInsideRoots(virtualFileAt(outside))).isFalse()
        assertThat(counter.isInsideRoots(virtualFileAt(outside), issueCount = 3)).isFalse()
        assertThat(counter.count).isEqualTo(4)
    }

    @Test
    fun `OutsideProjectIssueCounter drops a link inside the project that points outside it`() {
        val proj = projectRoot.newFolder("project").toPath()
        val outside = projectRoot.newFolder("outside").toPath().resolve("file.txt").also { Files.writeString(it, "x") }
        val link = createSymbolicLinkOrSkip(proj.resolve("outside-link"), outside)
        val counter = OutsideProjectIssueCounter(listOf(proj.toRealPath()))

        assertThat(counter.isInsideRoots(virtualFileAt(link))).isFalse()
        assertThat(counter.count).isEqualTo(1)
    }

    @Test
    fun `OutsideProjectIssueCounter resolves the real path of each file path once and counts every dropped issue`() {
        val proj = projectRoot.newFolder("project").toPath()
        val inside = proj.resolve("App.kt").also { Files.writeString(it, "x") }
        val outside = projectRoot.newFolder("outside").toPath().resolve("file.txt").also { Files.writeString(it, "x") }
        val counter = OutsideProjectIssueCounter(listOf(proj.toRealPath()))
        val resolvedPaths = mutableListOf<String>()

        mockkStatic(::isRealPathInsideAny)
        try {
            every { isRealPathInsideAny(any(), any()) } answers {
                resolvedPaths += firstArg<String>()
                callOriginal()
            }
            // A new VirtualFile each time: the result is kept per path, not per VirtualFile object.
            repeat(3) { assertThat(counter.isInsideRoots(virtualFileAt(inside))).isTrue() }
            assertThat(counter.isInsideRoots(virtualFileAt(outside))).isFalse()
            assertThat(counter.isInsideRoots(virtualFileAt(outside), issueCount = 2)).isFalse()
        } finally {
            unmockkStatic(::isRealPathInsideAny)
        }

        assertThat(resolvedPaths).containsExactly(inside.toString(), outside.toString())
        assertThat(counter.count).isEqualTo(3)
    }

    @Test
    fun `OutsideProjectIssueCounter counts issues added before their file is checked`() {
        val counter = OutsideProjectIssueCounter(emptyList())

        counter.add()
        counter.add(issueCount = 2)

        assertThat(counter.count).isEqualTo(3)
    }

    // The verification names the eager Logger.warn overload that the lazy warn extension calls.
    @Suppress("LazyLog")
    @Test
    fun `OutsideProjectIssueCounter logs the count in one warn line without the path`() {
        val proj = projectRoot.newFolder("project").toPath()
        val outside = projectRoot.newFolder("outside").toPath().resolve("file.txt").also { Files.writeString(it, "x") }
        val counter = OutsideProjectIssueCounter(listOf(proj.toRealPath()))
        counter.isInsideRoots(virtualFileAt(outside), issueCount = 2)
        val log = mock<Logger> { on { isWarnEnabled } doReturn true }

        counter.warnIfAny(log)

        verify(log).warn(eq("Code review issues not shown because their file is outside the project: 2"), isNull<Throwable>())
    }

    // The verification names the eager Logger.warn overload that the lazy warn extension calls.
    @Suppress("LazyLog")
    @Test
    fun `OutsideProjectIssueCounter names the unresolved content roots as the reason when there are no roots`() {
        val counter = OutsideProjectIssueCounter(emptyList())
        counter.add(issueCount = 2)
        val log = mock<Logger> { on { isWarnEnabled } doReturn true }

        counter.warnIfAny(log)

        verify(log).warn(eq("Code review issues not shown because no content root of the project could be resolved: 2"), isNull<Throwable>())
    }

    @Test
    fun `OutsideProjectIssueCounter logs nothing when no issue was dropped`() {
        val proj = projectRoot.newFolder("project").toPath()
        val inside = proj.resolve("App.kt").also { Files.writeString(it, "x") }
        val counter = OutsideProjectIssueCounter(listOf(proj.toRealPath()))
        counter.isInsideRoots(virtualFileAt(inside))
        val log = mock<Logger> { on { isWarnEnabled } doReturn true }
        val logWithoutRoots = mock<Logger> { on { isWarnEnabled } doReturn true }

        counter.warnIfAny(log)
        OutsideProjectIssueCounter(emptyList()).warnIfAny(logWithoutRoots)

        verifyNoInteractions(log, logWithoutRoots)
    }

    private fun virtualFileAt(nioPath: Path): VirtualFile = mock { on { path } doReturn nioPath.toString() }

    private fun createSymbolicLinkOrSkip(link: Path, target: Path): Path {
        try {
            Files.createSymbolicLink(link, target)
        } catch (e: Exception) {
            Assume.assumeNoException("symlinks are not supported on this platform", e)
        }
        return link
    }
}
