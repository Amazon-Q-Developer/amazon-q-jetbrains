// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.codescan

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import software.amazon.q.jetbrains.utils.rules.CodeInsightTestFixtureRule
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.utils.IssueSeverity
import software.aws.toolkits.jetbrains.services.codewhisperer.util.CodeWhispererConstants
import software.aws.toolkits.resources.message
import java.awt.Component
import java.awt.Container
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.RepaintManager
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeModel
import javax.swing.tree.TreeNode
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Checks that only the EDT builds or redraws the results view, what it shows, and which range highlighters are disposed.
 * In these tests, an empty runOnEdtInAnyModality {} runs after the tasks that the code before it sent to the EDT.
 */
class CodeWhispererCodeScanManagerResultsViewTest : CodeWhispererCodeScanTestBase(CodeInsightTestFixtureRule()) {

    @Test
    fun `showing a scan in progress builds the results view on the EDT`() {
        assertResultsViewBuiltOnEdt(shows = message("codewhisperer.codescan.scan_in_progress")) { manager -> manager.showScanInProgress() }
    }

    @Test
    fun `showing a scan stopping builds the results view on the EDT`() {
        assertResultsViewBuiltOnEdt(shows = message("codewhisperer.codescan.stopping_scan")) { manager -> manager.showScanStopping() }
    }

    @Test
    fun `a failed scan builds the results view on the EDT`() {
        // handleException shows this message for the IllegalStateException that failScan passes.
        assertResultsViewBuiltOnEdt(shows = message("codewhisperer.codescan.cannot_read_file")) { manager -> failScan(manager) }
    }

    @Test
    fun `a cancelled scan builds the results view on the EDT`() {
        // A cancelled scan does not show the error message for a cancellation. A new view already shows the default
        // text, so the next test checks that a cancelled scan resets the view.
        assertResultsViewBuiltOnEdt(
            shows = message("codewhisperer.codescan.run_scan_info"),
            hides = message("codewhisperer.codescan.cancelled_by_user_exception"),
        ) { manager -> cancelScan(manager) }
    }

    @Test
    fun `a cancelled scan replaces the stopping indicator with the default view`() {
        // Stopping a scan shows the stopping indicator first, then cancels the scan.
        val manager = newScanManager()
        manager.showScanStopping()
        runOnEdtInAnyModality {}
        assertThat(shownTexts(manager)).contains(message("codewhisperer.codescan.stopping_scan"))

        cancelScan(manager)

        runOnEdtInAnyModality {}
        assertThat(shownTexts(manager))
            .contains(message("codewhisperer.codescan.run_scan_info"))
            .doesNotContain(message("codewhisperer.codescan.stopping_scan"))
    }

    @Test
    fun `a scan error builds the results view on the EDT`() {
        assertResultsViewBuiltOnEdt(shows = message("codewhisperer.codescan.run_scan_error")) { manager ->
            manager.handleError(EmptyCoroutineContext, NoClassDefFoundError("missing class"))
        }
    }

    @Test
    fun `a failed scan builds the results view while a modal dialog is open`() {
        val manager = newScanManager()
        // An open modal dialog puts the EDT in a modal state, as enterModal does here.
        val dialog = Any()
        runOnEdtInAnyModality { LaterInvocator.enterModal(dialog) }
        try {
            failScan(manager)
            // Queued after the change that the failure sent to the EDT, so it runs after that change.
            runOnEdtInAnyModality {}
            assertThat(manager.isResultsViewBuilt()).isTrue()
        } finally {
            runOnEdtInAnyModality { LaterInvocator.leaveModal(dialog) }
        }
    }

    @Test
    fun `a change queued before the project is disposed does not build the results view`() {
        val disposed = AtomicBoolean(false)
        val manager = newScanManager(mock<Project> { on { isDisposed } doAnswer { disposed.get() } })
        whileEdtIsHeld {
            failScan(manager)
            // The change is queued while the project is open, and the project is disposed before the EDT runs it.
            disposed.set(true)
        }

        // Queued after the change that the failure sent to the EDT, so it runs after that change.
        runOnEdtInAnyModality {}
        assertThat(manager.isResultsViewBuilt()).isFalse()
    }

    @Test
    fun `invalidating a finding before the results view is built does not build it`() {
        val manager = newScanManager()
        val node = DefaultMutableTreeNode(finding())

        manager.invalidateScanNodes(listOf(node))

        runOnEdtInAnyModality {}
        assertThat((node.userObject as CodeWhispererCodeScanIssue).isInvalid).isTrue()
        assertThat(manager.isResultsViewBuilt()).isFalse()
        assertThat(manager.getResultsView()).isNull()
    }

    @Test
    fun `invalidating a finding changes it at once and redraws its node on the EDT`() {
        val manager = managerWithResultsView()
        val node = DefaultMutableTreeNode(finding())
        val redrawnOnEdt = CopyOnWriteArrayList<Pair<TreeNode?, Boolean>>()
        val model = object : DefaultTreeModel(DefaultMutableTreeNode().apply { add(node) }) {
            override fun nodeChanged(changed: TreeNode?) {
                redrawnOnEdt.add(changed to ApplicationManager.getApplication().isDispatchThread)
                super.nodeChanged(changed)
            }
        }
        runOnEdtInAnyModality { manager.getScanTree().model = model }

        whileEdtIsHeld {
            manager.invalidateScanNodes(listOf(node))
            // The document listener reads the finding right after this call, so the change cannot wait for the EDT.
            assertThat((node.userObject as CodeWhispererCodeScanIssue).isInvalid).isTrue()
            assertThat(redrawnOnEdt).isEmpty()
        }

        runOnEdtInAnyModality {}
        assertThat(redrawnOnEdt).containsExactly(node to true)
    }

    @Test
    fun `invalidating a finding on the EDT changes it without an error when the tree model is not a DefaultTreeModel`() {
        val manager = managerWithResultsView()
        val node = DefaultMutableTreeNode(finding())
        val model: TreeModel = object : TreeModel by DefaultTreeModel(DefaultMutableTreeNode().apply { add(node) }) {}
        runOnEdtInAnyModality { manager.getScanTree().model = model }

        // On the EDT the redraw runs inside this call, so an exception from the redraw reaches the test.
        runInEdtAndWait { manager.invalidateScanNodes(listOf(node)) }

        assertThat((node.userObject as CodeWhispererCodeScanIssue).isInvalid).isTrue()
    }

    @Test
    fun `invalidating a finding on the EDT skips its highlighter when the highlighter is no longer valid`() {
        val manager = newScanManager()
        renderHighlightedFindings(manager)
        val node = scanNodes(manager).first()
        val highlighter = checkNotNull((node.userObject as CodeWhispererCodeScanIssue).rangeHighlighter)
        runInEdtAndWait { highlighter.dispose() }

        // On the EDT the highlighter removal runs inside this call, so an exception from it reaches the test.
        assertThatCode { runInEdtAndWait { manager.invalidateScanNodes(listOf(node)) } }.doesNotThrowAnyException()

        assertThat((node.userObject as CodeWhispererCodeScanIssue).isInvalid).isTrue()
    }

    @Test
    fun `invalidating a finding on the EDT repaints the results tree when the tree model is not a DefaultTreeModel`() {
        val manager = managerWithResultsView()
        val node = DefaultMutableTreeNode(finding())
        val model: TreeModel = object : TreeModel by DefaultTreeModel(DefaultMutableTreeNode().apply { add(node) }) {}
        val tree = runInEdtAndGet { manager.getScanTree().also { it.model = model } }
        val repaintRequests = CopyOnWriteArrayList<JComponent>()

        runInEdtAndWait {
            val previous = RepaintManager.currentManager(tree)
            RepaintManager.setCurrentManager(object : RepaintManager() {
                override fun addDirtyRegion(c: JComponent?, x: Int, y: Int, w: Int, h: Int) {
                    c?.let { repaintRequests.add(it) }
                }
            })
            try {
                manager.invalidateScanNodes(listOf(node))
            } finally {
                RepaintManager.setCurrentManager(previous)
            }
        }

        assertThat(repaintRequests).contains(tree)
    }

    @Test
    fun `invalidated findings change at once, and all their highlighters are erased before any of them is redrawn`() {
        val manager = newScanManager()
        val (_, findings) = renderHighlightedFindings(manager)
        val nodes = scanNodes(manager)
        val highlighters = findings.map { checkNotNull(it.rangeHighlighter) }
        val highlightersErasedAtRedraw = CopyOnWriteArrayList<Boolean>()
        val model = object : DefaultTreeModel(runInEdtAndGet { manager.getScanTree().model.root as TreeNode }) {
            override fun nodeChanged(changed: TreeNode?) {
                highlightersErasedAtRedraw.add(highlighters.none { it.isValid })
                super.nodeChanged(changed)
            }
        }
        runOnEdtInAnyModality { manager.getScanTree().model = model }

        whileEdtIsHeld {
            manager.invalidateScanNodes(nodes)
            assertThat(nodes).allMatch { (it.userObject as CodeWhispererCodeScanIssue).isInvalid }
            assertThat(highlighters).allMatch { it.isValid }
            assertThat(highlightersErasedAtRedraw).isEmpty()
        }

        runOnEdtInAnyModality {}
        assertThat(highlightersErasedAtRedraw).containsExactly(true, true)
    }

    @Test
    fun `moved findings change at once and are all redrawn on the EDT`() {
        val manager = newScanManager()
        val (document, findings) = renderHighlightedFindings(manager)
        val nodes = scanNodes(manager)
        val redrawnOnEdt = CopyOnWriteArrayList<Pair<TreeNode?, Boolean>>()
        val model = object : DefaultTreeModel(runInEdtAndGet { manager.getScanTree().model.root as TreeNode }) {
            override fun nodeChanged(changed: TreeNode?) {
                redrawnOnEdt.add(changed to ApplicationManager.getApplication().isDispatchThread)
                super.nodeChanged(changed)
            }
        }
        runOnEdtInAnyModality { manager.getScanTree().model = model }
        runInEdtAndWait { WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, "\n\n") } }

        whileEdtIsHeld {
            manager.updateScanNodes(findings.first().file)
            // The next document event can read the findings before the EDT runs, so the changes cannot wait for it.
            assertThat(nodes.map { (it.userObject as CodeWhispererCodeScanIssue).startLine })
                .containsExactlyInAnyOrderElementsOf(findings.map { it.startLine + 2 })
            assertThat(redrawnOnEdt).isEmpty()
        }

        runOnEdtInAnyModality {}
        assertThat(redrawnOnEdt).containsExactlyInAnyOrderElementsOf(nodes.map { it to true })
    }

    @Test
    fun `reset disposes the range highlighter of every finding and empties the lookup`() {
        val manager = newScanManager()
        val (_, findings) = renderHighlightedFindings(manager)
        val file = findings.first().file
        val highlighters = findings.map { checkNotNull(it.rangeHighlighter) }
        assertThat(manager.hasScanNodes(file)).isTrue()

        manager.reset()

        runOnEdtInAnyModality {}
        assertThat(highlighters).noneMatch { it.isValid }
        assertThat(manager.hasScanNodes(file)).isFalse()
    }

    @Test
    fun `removing a finding by its ID on the EDT disposes its range highlighter at once and takes it out of the results tree`() {
        val manager = newScanManager()
        val (_, findings) = renderHighlightedFindings(manager)
        val (removed, kept) = findings
        val removedHighlighter = checkNotNull(removed.rangeHighlighter)

        // Callers run on the EDT: the Ignore button and, when auto scan is on, the hover popup's button that applies a suggested fix.
        runInEdtAndWait {
            manager.removeIssueByFindingId(removed, removed.findingId)
            assertThat(removedHighlighter.isValid).isFalse()
        }

        assertThat(scanNodes(manager).map { (it.userObject as CodeWhispererCodeScanIssue).findingId }).containsExactly(kept.findingId)
        assertThat(checkNotNull(kept.rangeHighlighter).isValid).isTrue()
    }

    @Test
    fun `removing a finding by its ID on the EDT skips its highlighter when the highlighter is no longer valid`() {
        val manager = newScanManager()
        val (_, findings) = renderHighlightedFindings(manager)
        val (removed, kept) = findings
        runInEdtAndWait { checkNotNull(removed.rangeHighlighter).dispose() }

        assertThatCode { runInEdtAndWait { manager.removeIssueByFindingId(removed, removed.findingId) } }.doesNotThrowAnyException()

        assertThat(scanNodes(manager).map { (it.userObject as CodeWhispererCodeScanIssue).findingId }).containsExactly(kept.findingId)
    }

    @Test
    fun `invalidating findings while a modal dialog is open removes their highlighters and redraws their nodes`() {
        val manager = newScanManager()
        val (_, findings) = renderHighlightedFindings(manager)
        val nodes = scanNodes(manager)
        val highlighters = findings.map { checkNotNull(it.rangeHighlighter) }
        val redrawn = CopyOnWriteArrayList<TreeNode?>()
        val model = object : DefaultTreeModel(runInEdtAndGet { manager.getScanTree().model.root as TreeNode }) {
            override fun nodeChanged(changed: TreeNode?) {
                redrawn.add(changed)
                super.nodeChanged(changed)
            }
        }
        runOnEdtInAnyModality { manager.getScanTree().model = model }
        val dialog = Any()
        runOnEdtInAnyModality { LaterInvocator.enterModal(dialog) }
        try {
            manager.invalidateScanNodes(nodes)
            runOnEdtInAnyModality {}
            assertThat(highlighters).noneMatch { it.isValid }
            assertThat(redrawn).containsExactlyInAnyOrderElementsOf(nodes)
        } finally {
            runOnEdtInAnyModality { LaterInvocator.leaveModal(dialog) }
        }
    }

    private fun failScan(manager: CodeWhispererCodeScanManager) {
        manager.handleException(EmptyCoroutineContext, IllegalStateException("scan failed"), CodeWhispererConstants.CodeAnalysisScope.FILE)
    }

    // Reports the failure of a scan whose coroutine was cancelled, as after the user stops the scan.
    private fun cancelScan(manager: CodeWhispererCodeScanManager) {
        val cancelledScan = Job().apply { cancel() }
        manager.handleException(cancelledScan, CancellationException("scan cancelled"), CodeWhispererConstants.CodeAnalysisScope.FILE)
    }

    private fun assertResultsViewBuiltOnEdt(shows: String, hides: String? = null, viewChange: (CodeWhispererCodeScanManager) -> Unit) {
        // A new manager, because the project's manager can already hold a view that another test built.
        val manager = newScanManager()
        whileEdtIsHeld {
            viewChange(manager)
            // The EDT is held, so a change sent to it cannot have run yet.
            assertThat(manager.isResultsViewBuilt()).isFalse()
        }

        // Queued after the change that was sent to the EDT, so it runs after that change.
        runOnEdtInAnyModality {}
        assertThat(manager.isResultsViewBuilt()).isTrue()
        val texts = shownTexts(manager)
        assertThat(texts).contains(shows)
        hides?.let { assertThat(texts).doesNotContain(it) }
    }

    // A manager whose results view is already built on the EDT, as it is after a chat or project scan has started.
    private fun managerWithResultsView(): CodeWhispererCodeScanManager {
        val manager = newScanManager()
        manager.showScanInProgress()
        runOnEdtInAnyModality {}
        return manager
    }

    // Reads, on the EDT, the text of every label that the results view shows. Hidden components and their children are skipped.
    private fun shownTexts(manager: CodeWhispererCodeScanManager): List<String> = runInEdtAndGet {
        fun texts(component: Component): List<String> = when {
            !component.isVisible -> emptyList()
            component is JLabel -> listOfNotNull(component.text)
            component is Container -> component.components.flatMap { texts(it) }
            else -> emptyList()
        }
        texts(checkNotNull(manager.getResultsView()) { "The results view is not built" })
    }

    private fun newScanManager(scanProject: Project = project): CodeWhispererCodeScanManager {
        val scope = CoroutineScope(SupervisorJob())
        Disposer.register(disposableRule.disposable) { scope.cancel() }
        return CodeWhispererCodeScanManager(scanProject, scope).also { Disposer.register(disposableRule.disposable, it) }
    }

    private fun finding(): CodeWhispererCodeScanIssue =
        createCodeScanIssue(project, projectRule.fixture.addFileToProject("reviewed.txt", reviewedText()).virtualFile)

    // Renders two findings of one file in [manager]'s results view and gives each a range highlighter, as the IDE does
    // for a finding shown in an editor. Returns the file's document and the findings.
    private fun renderHighlightedFindings(manager: CodeWhispererCodeScanManager): Pair<Document, List<CodeWhispererCodeScanIssue>> {
        val file = projectRule.fixture.addFileToProject("reviewed.txt", reviewedText()).virtualFile
        val first = createCodeScanIssue(project, file)
        // Grouped by severity (the default), the results tree keeps only findings whose severity is a filter name.
        val findings = listOf(
            first.copy(severity = IssueSeverity.HIGH.displayName),
            first.copy(findingId = "${first.findingId}-2", startLine = 17, endLine = 18, severity = IssueSeverity.HIGH.displayName),
        )
        runBlocking { manager.testRenderResponseOnUIThread(findings, listOf(file)) }
        val document = checkNotNull(runReadActionBlocking { FileDocumentManager.getInstance().getDocument(file) })
        findings.forEach { highlight(it, document) }
        return document to findings
    }

    private fun scanNodes(manager: CodeWhispererCodeScanManager): List<DefaultMutableTreeNode> = runInEdtAndGet {
        (manager.getScanTree().model.root as DefaultMutableTreeNode).depthFirstEnumeration().toList()
            .map { it as DefaultMutableTreeNode }
            .filter { it.userObject is CodeWhispererCodeScanIssue }
    }
}
