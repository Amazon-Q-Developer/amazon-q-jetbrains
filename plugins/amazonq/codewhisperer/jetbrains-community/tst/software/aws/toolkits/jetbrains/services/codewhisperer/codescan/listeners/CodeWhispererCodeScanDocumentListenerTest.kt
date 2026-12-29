// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.codescan.listeners

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import software.amazon.q.jetbrains.utils.rules.CodeInsightTestFixtureRule
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.CodeWhispererCodeScanIssue
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.CodeWhispererCodeScanManager
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.CodeWhispererCodeScanTestBase
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.utils.IssueGroupingStrategy
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.utils.IssueSeverity
import software.aws.toolkits.jetbrains.services.codewhisperer.credentials.CodeWhispererLoginType
import software.aws.toolkits.jetbrains.services.codewhisperer.explorer.CodeWhispererExplorerActionManager
import software.aws.toolkits.jetbrains.services.codewhisperer.util.CodeWhispererConstants
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeNode

/**
 * The listener receives changes to every document in the IDE, and some documents (for example the terminal's
 * output) change without a read lock. Each test makes a real edit, then passes its event to the listener from
 * the test thread, which has no read access. The test logger turns a logged threading error into a failure.
 */
class CodeWhispererCodeScanDocumentListenerTest : CodeWhispererCodeScanTestBase(CodeInsightTestFixtureRule()) {
    private lateinit var scanManager: CodeWhispererCodeScanManager
    private lateinit var listener: CodeWhispererCodeScanDocumentListener

    @Before
    fun createListener() {
        scanManager = CodeWhispererCodeScanManager.getInstance(project)
        listener = CodeWhispererCodeScanDocumentListener(project)
        assertThat(ApplicationManager.getApplication().isReadAccessAllowed).isFalse()
    }

    @Test
    fun `replacing the text of a document without findings does not need read access`() {
        val file = LightVirtualFile("output.txt", reviewedText())
        val document = documentOf(file)
        // The listener returns early for a document without a file. This one has a file, like the terminal's output.
        assertThat(FileDocumentManager.getInstance().getFile(document)).isSameAs(file)
        // The terminal restores its output with setText, so this test makes the same kind of change.
        val event = edit(document) { setText("restored output\n" + reviewedText()) }

        assertThatCode { listener.documentChanged(event) }.doesNotThrowAnyException()
    }

    @Test
    fun `a change to a document without findings skips the finding updates`() {
        project.replaceService(CodeWhispererCodeScanManager::class.java, scanManagerSpy, disposableRule.disposable)
        val file = LightVirtualFile("output.txt", reviewedText())
        val document = documentOf(file)
        // Without a file, the listener would return before the code under test.
        assertThat(FileDocumentManager.getInstance().getFile(document)).isSameAs(file)
        val event = edit(document) { insertString(0, "\n") }

        listener.documentChanged(event)

        // getScanTree() builds the results view if it does not exist yet, so the listener must not call it.
        verify(scanManagerSpy, never()).getScanTree()
        verify(scanManagerSpy, never()).updateScanNodesForOffSet(any(), any(), any())
        verify(scanManagerSpy, never()).invalidateFindingsOverlapping(any(), any())
        verify(scanManagerSpy, never()).updateScanNodes(any())
    }

    @Test
    fun `a change to the selected file without findings still schedules an auto scan`() {
        project.replaceService(CodeWhispererCodeScanManager::class.java, scanManagerSpy, disposableRule.disposable)
        doNothing().whenever(scanManagerSpy).createDebouncedRunCodeScan(any(), any(), any(), any())
        ApplicationManager.getApplication().replaceService(
            CodeWhispererExplorerActionManager::class.java,
            mock {
                on { isAutoEnabledForCodeScan() } doReturn true
                on { checkActiveCodeWhispererConnectionType(any()) } doReturn CodeWhispererLoginType.Accountless
            },
            disposableRule.disposable
        )
        val file = projectRule.fixture.addFileToProject("selected.txt", reviewedText()).virtualFile
        runInEdtAndWait { projectRule.fixture.openFileInEditor(file) }
        val event = edit(documentOf(file)) { insertString(0, "\n") }

        listener.documentChanged(event)

        verify(scanManagerSpy).createDebouncedRunCodeScan(eq(CodeWhispererConstants.CodeAnalysisScope.FILE), any(), any(), any())
    }

    @Test
    fun `inserting lines above a finding moves the finding down by the inserted line count`() {
        val (finding, document) = renderFinding()
        val event = edit(document) { insertString(0, "\n\n") }

        listener.documentChanged(event)

        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine + 2)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine + 2)
    }

    @Test
    fun `inserting a line at the start of the line after a multi-line finding leaves the finding in place`() {
        val (finding, document) = renderFinding()
        // Issue lines are 1-based and document lines 0-based, so this offset is the start of the line after the finding.
        val belowFinding = document.getLineStartOffset(finding.endLine)
        val event = edit(document) { insertString(belowFinding, "\n") }

        listener.documentChanged(event)

        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine)
    }

    @Test
    fun `inserting a line at the start of the line after a single-line finding leaves the finding in place`() {
        val (finding, document) = renderFinding(singleLine = true)
        val belowFinding = document.getLineStartOffset(finding.endLine)
        val event = edit(document) { insertString(belowFinding, "\n") }

        listener.documentChanged(event)

        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine)
    }

    @Test
    fun `a line break typed at the end of a single-line finding's line leaves the finding in place and valid`() {
        val (finding, document) = renderFinding(singleLine = true)
        val endOfFindingLine = document.getLineEndOffset(finding.startLine - 1)
        val event = edit(document) { insertString(endOfFindingLine, "\n") }

        listener.documentChanged(event)

        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine)
        assertThat(renderedFinding().isInvalid).isFalse()
    }

    @Test
    fun `a line break inserted on a finding's first line before its start column moves the finding down by one line`() {
        val (finding, document) = renderFinding()
        assertThat(finding.startCol).isGreaterThan(1)
        val beforeStartColumn = document.getLineStartOffset(finding.startLine - 1) + finding.startCol - 2
        val event = edit(document) { insertString(beforeStartColumn, "\n") }

        listener.documentChanged(event)

        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine + 1)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine + 1)
    }

    @Test
    fun `a line break inserted at a finding's start offset marks the finding invalid and moves its lines down by one`() {
        val (finding, document) = renderFinding()
        val event = edit(document) { insertString(checkNotNull(finding.textRange).startOffset, "\n") }

        listener.documentChanged(event)

        // An empty edited range at a finding's start offset counts as an overlap (TextRange.overlaps), so the finding is invalid.
        assertThat(renderedFinding().isInvalid).isTrue()
        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine + 1)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine + 1)
    }

    @Test
    fun `deleting a line break above a finding moves the finding up`() {
        val (finding, document) = renderFinding()
        val firstLineBreak = document.getLineEndOffset(0)
        val event = edit(document) { deleteString(firstLineBreak, firstLineBreak + 1) }

        listener.documentChanged(event)

        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine - 1)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine - 1)
    }

    @Test
    fun `deleting the line directly above a finding moves the finding up by one line and leaves it valid`() {
        val (finding, document) = renderFinding()
        val lineAboveStart = document.getLineStartOffset(finding.startLine - 2)
        val firstLineStart = document.getLineStartOffset(finding.startLine - 1)
        val event = edit(document) { deleteString(lineAboveStart, firstLineStart) }

        listener.documentChanged(event)

        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine - 1)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine - 1)
        assertThat(renderedFinding().isInvalid).isFalse()
    }

    @Test
    fun `a deletion that starts above a finding and ends inside it marks the finding invalid`() {
        val (finding, document) = renderFinding()
        val lineAboveStart = document.getLineStartOffset(finding.startLine - 2)
        val insideFinding = checkNotNull(finding.textRange).startOffset + 1
        val event = edit(document) { deleteString(lineAboveStart, insideFinding) }

        listener.documentChanged(event)

        assertThat(renderedFinding().isInvalid).isTrue()
    }

    @Test
    fun `inserting lines above a finding without a highlighter stores its new lines in the scan results`() {
        useNewScanManager()
        val (finding, document) = addFindingToScanResults()
        val event = edit(document) { insertString(0, "\n\n") }

        listener.documentChanged(event)

        val movedNode = renderedNode()
        rebuildResultsTree()
        assertThat(renderedNode()).isNotSameAs(movedNode)
        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine + 2)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine + 2)
    }

    @Test
    fun `inserting lines above a finding without a highlighter moves its text range with its code`() {
        val (finding, document) = renderFinding()
        val event = edit(document) { insertString(0, "\n\n") }

        listener.documentChanged(event)

        assertThat(renderedFinding().textRange).isEqualTo(checkNotNull(finding.textRange).shiftRight(2))
        assertThat(renderedFinding().codeText).isEqualTo(finding.codeText)
    }

    @Test
    fun `a deletion from above into a finding without a highlighter keeps the finding out of the rebuilt results tree`() {
        useNewScanManager()
        val (finding, document) = addFindingToScanResults()
        val lineAboveStart = document.getLineStartOffset(finding.startLine - 2)
        val insideFinding = checkNotNull(finding.textRange).startOffset + 1
        val event = edit(document) { deleteString(lineAboveStart, insideFinding) }

        listener.documentChanged(event)

        assertThat(renderedFinding().isInvalid).isTrue()
        rebuildResultsTree()
        assertThat(renderedNodes()).isEmpty()
    }

    @Test
    fun `inserting lines above findings without a highlighter redraws their nodes on the EDT without calling getScanTree`() {
        val file = projectRule.fixture.addFileToProject("reviewed.txt", reviewedText()).virtualFile
        val first = createCodeScanIssue(project, file).copy(severity = IssueSeverity.HIGH.displayName)
        val findings = listOf(first, first.copy(findingId = "${first.findingId}-2", startLine = 17, endLine = 18))
        runBlocking { scanManager.testRenderResponseOnUIThread(findings, listOf(file)) }
        val nodes = renderedNodes()
        assertThat(nodes).hasSize(2)
        val redrawnOnEdt = recordRedraws()
        project.replaceService(CodeWhispererCodeScanManager::class.java, scanManagerSpy, disposableRule.disposable)
        val event = edit(documentOf(file)) { insertString(0, "\n\n") }

        listener.documentChanged(event)

        runOnEdtInAnyModality {}
        assertThat(redrawnOnEdt).containsExactlyInAnyOrderElementsOf(nodes.map { it to true })
        verify(scanManagerSpy, never()).getScanTree()
    }

    @Test
    fun `typing a character above a finding without a highlighter redraws no node and leaves the finding's lines unchanged`() {
        val (finding, document) = renderFinding()
        val redrawnOnEdt = recordRedraws()
        val event = edit(document) { insertString(0, "x") }

        listener.documentChanged(event)

        runOnEdtInAnyModality {}
        assertThat(redrawnOnEdt).isEmpty()
        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine)
        assertThat(renderedFinding().endLine).isEqualTo(finding.endLine)
    }

    @Test
    fun `typing inside a finding marks the finding invalid`() {
        val (finding, document) = renderFinding()
        val insideFinding = checkNotNull(finding.textRange).startOffset + 1
        val event = edit(document) { insertString(insideFinding, "x") }

        listener.documentChanged(event)

        assertThat(renderedFinding().isInvalid).isTrue()
    }

    @Test
    fun `typing inside a finding marks it invalid without calling getScanTree`() {
        val (finding, document) = renderFinding()
        project.replaceService(CodeWhispererCodeScanManager::class.java, scanManagerSpy, disposableRule.disposable)
        val insideFinding = checkNotNull(finding.textRange).startOffset + 1
        val event = edit(document) { insertString(insideFinding, "x") }

        listener.documentChanged(event)

        verify(scanManagerSpy, never()).getScanTree()
        // The change still reached the finding, so the check above did not pass because the listener did nothing.
        assertThat(renderedFinding().isInvalid).isTrue()
    }

    @Test
    fun `inserting lines above a highlighted finding moves the finding to its highlighted range`() {
        val (finding, document) = renderFinding()
        val highlighter = highlight(finding, document)
        project.replaceService(CodeWhispererCodeScanManager::class.java, scanManagerSpy, disposableRule.disposable)
        val event = edit(document) { insertString(0, "\n\n") }

        listener.documentChanged(event)

        assertThat(renderedFinding().textRange).isEqualTo(TextRange(highlighter.startOffset, highlighter.endOffset))
        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine + 2)
        verify(scanManagerSpy, never()).getScanTree()
    }

    @Test
    fun `a line break before a highlighted finding's start column moves the finding to its highlighted range`() {
        val (finding, document) = renderFinding()
        assertThat(finding.startCol).isGreaterThan(1)
        val highlighter = highlight(finding, document)
        project.replaceService(CodeWhispererCodeScanManager::class.java, scanManagerSpy, disposableRule.disposable)
        val beforeStartColumn = document.getLineStartOffset(finding.startLine - 1) + finding.startCol - 2
        val event = edit(document) { insertString(beforeStartColumn, "\n") }

        listener.documentChanged(event)

        val highlightedStartLine = document.getLineNumber(highlighter.startOffset)
        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine + 1)
        assertThat(renderedFinding().startCol).isEqualTo(highlighter.startOffset - document.getLineStartOffset(highlightedStartLine) + 1)
        verify(scanManagerSpy, never()).getScanTree()
    }

    @Test
    fun `typing inside a highlighted finding marks it invalid at once and disposes its highlighter on the EDT`() {
        val (finding, document) = renderFinding()
        val highlighter = highlight(finding, document)
        val node = renderedNode()
        val insideFinding = checkNotNull(finding.textRange).startOffset + 1
        val event = edit(document) { insertString(insideFinding, "x") }

        whileEdtIsHeld {
            listener.documentChanged(event)
            // The finding changes on this thread. The highlighter is removed on the EDT, which is still held here.
            assertThat((node.userObject as CodeWhispererCodeScanIssue).isInvalid).isTrue()
            assertThat(highlighter.isValid).isTrue()
        }

        runOnEdtInAnyModality {}
        assertThat(highlighter.isValid).isFalse()
    }

    @Test
    fun `a change to the selected file with findings moves the finding and still schedules an auto scan`() {
        val (finding, document) = renderFinding()
        project.replaceService(CodeWhispererCodeScanManager::class.java, scanManagerSpy, disposableRule.disposable)
        doNothing().whenever(scanManagerSpy).createDebouncedRunCodeScan(any(), any(), any(), any())
        ApplicationManager.getApplication().replaceService(
            CodeWhispererExplorerActionManager::class.java,
            mock {
                on { isAutoEnabledForCodeScan() } doReturn true
                on { checkActiveCodeWhispererConnectionType(any()) } doReturn CodeWhispererLoginType.Accountless
            },
            disposableRule.disposable
        )
        runInEdtAndWait { projectRule.fixture.openFileInEditor(finding.file) }
        val event = edit(document) { insertString(0, "\n") }

        listener.documentChanged(event)

        assertThat(renderedFinding().startLine).isEqualTo(finding.startLine + 1)
        verify(scanManagerSpy).createDebouncedRunCodeScan(eq(CodeWhispererConstants.CodeAnalysisScope.FILE), any(), any(), any())
    }

    private fun renderFinding(singleLine: Boolean = false): Pair<CodeWhispererCodeScanIssue, Document> {
        val file = projectRule.fixture.addFileToProject("reviewed.txt", reviewedText()).virtualFile
        val issue = createCodeScanIssue(project, file)
        // Grouped by severity (the default), the results tree keeps only findings whose severity is a filter name.
        val finding = issue.copy(severity = IssueSeverity.HIGH.displayName, endLine = if (singleLine) issue.startLine else issue.endLine)
        runBlocking { scanManager.testRenderResponseOnUIThread(listOf(finding), listOf(file)) }
        assertThat(renderedFinding().findingId).isEqualTo(finding.findingId)
        return finding to documentOf(file)
    }

    // Adds a finding with no code snippet to the scan results, as chat does, and renders the results tree from them.
    private fun addFindingToScanResults(): Pair<CodeWhispererCodeScanIssue, Document> {
        val file = projectRule.fixture.addFileToProject("reviewed.txt", reviewedText()).virtualFile
        val finding = createCodeScanIssue(project, file).copy(severity = IssueSeverity.HIGH.displayName, codeSnippet = emptyList())
        runBlocking { scanManager.addOnDemandIssues(listOf(finding), listOf(file), CodeWhispererConstants.CodeAnalysisScope.AGENTIC).join() }
        assertThat(renderedFinding().findingId).isEqualTo(finding.findingId)
        return finding to documentOf(file)
    }

    // Makes a new manager the project's scan manager for this test, so that its scan results start empty.
    private fun useNewScanManager() {
        val scope = CoroutineScope(SupervisorJob())
        Disposer.register(disposableRule.disposable) { scope.cancel() }
        scanManager = CodeWhispererCodeScanManager(project, scope).also { Disposer.register(disposableRule.disposable, it) }
        project.replaceService(CodeWhispererCodeScanManager::class.java, scanManager, disposableRule.disposable)
    }

    // Reads the results tree on the EDT. Only the listener call has to run on the thread without read access.
    private fun renderedNodes(): List<DefaultMutableTreeNode> = runInEdtAndGet {
        val root = scanManager.getScanTree().model.root as DefaultMutableTreeNode
        root.depthFirstEnumeration().toList()
            .map { it as DefaultMutableTreeNode }
            .filter { it.userObject is CodeWhispererCodeScanIssue }
    }

    private fun renderedNode(): DefaultMutableTreeNode = renderedNodes().single()

    // Selecting a grouping, even the current one, rebuilds the results tree from the scan results.
    private fun rebuildResultsTree() = runInEdtAndWait { scanManager.setGroupingStrategySelected(IssueGroupingStrategy.SEVERITY) }

    // Gives the results tree a model that records each redrawn node and whether the redraw ran on the EDT.
    private fun recordRedraws(): List<Pair<TreeNode?, Boolean>> {
        val redrawn = CopyOnWriteArrayList<Pair<TreeNode?, Boolean>>()
        val model = object : DefaultTreeModel(runInEdtAndGet { scanManager.getScanTree().model.root as TreeNode }) {
            override fun nodeChanged(changed: TreeNode?) {
                redrawn.add(changed to ApplicationManager.getApplication().isDispatchThread)
                super.nodeChanged(changed)
            }
        }
        runInEdtAndWait { scanManager.getScanTree().model = model }
        return redrawn
    }

    private fun renderedFinding(): CodeWhispererCodeScanIssue = renderedNode().userObject as CodeWhispererCodeScanIssue

    private fun documentOf(file: VirtualFile): Document =
        checkNotNull(runReadActionBlocking { FileDocumentManager.getInstance().getDocument(file) }) { "No document for ${file.name}" }

    // Makes the edit in a write action on the EDT and returns the event the platform sent for it. The document
    // already holds the change, as it does when the IDE calls the listener.
    private fun edit(document: Document, change: Document.() -> Unit): DocumentEvent {
        var event: DocumentEvent? = null
        val captureScope = Disposer.newDisposable()
        val capture = object : DocumentListener {
            override fun documentChanged(e: DocumentEvent) {
                event = e
            }
        }
        document.addDocumentListener(capture, captureScope)
        try {
            runInEdtAndWait { WriteCommandAction.runWriteCommandAction(project) { document.change() } }
        } finally {
            Disposer.dispose(captureScope)
        }
        return checkNotNull(event) { "The edit sent no document event" }
    }
}
