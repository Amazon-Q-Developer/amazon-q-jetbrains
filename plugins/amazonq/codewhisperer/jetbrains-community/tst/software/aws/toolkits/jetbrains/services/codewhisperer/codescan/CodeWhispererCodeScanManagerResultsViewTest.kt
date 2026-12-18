// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.codescan

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.runInEdtAndGet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import software.amazon.q.jetbrains.utils.rules.CodeInsightTestFixtureRule
import software.aws.toolkits.jetbrains.services.codewhisperer.util.CodeWhispererConstants
import software.aws.toolkits.resources.message
import java.awt.Component
import java.awt.Container
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JLabel
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeModel
import javax.swing.tree.TreeNode
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Scan start, stop and failure run on background threads, the document listener runs on the thread that delivers the
 * event, and the results view is a Swing component. These tests make those view changes from the test thread and check
 * that only the EDT builds or redraws the view, and what the view then shows.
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
        // handleException shows this message for an IllegalStateException.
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
        // Queued after the change that showScanStopping sent to the EDT, so it runs after that change.
        runOnEdtInAnyModality {}
        assertThat(shownTexts(manager)).contains(message("codewhisperer.codescan.stopping_scan"))

        cancelScan(manager)

        // Queued after the change that the cancellation sent to the EDT, so it runs after that change.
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
    fun `a node update before the results view is built does not build it`() {
        val manager = newScanManager()
        val issue = finding()
        val node = DefaultMutableTreeNode(issue)

        manager.updateScanNode(node, issue.copy(isInvalid = true))

        // Queued after any change that the update sent to the EDT, so it runs after that change.
        runOnEdtInAnyModality {}
        assertThat((node.userObject as CodeWhispererCodeScanIssue).isInvalid).isTrue()
        assertThat(manager.isResultsViewBuilt()).isFalse()
    }

    @Test
    fun `a node update changes the finding at once and redraws the node on the EDT`() {
        val manager = managerWithResultsView()
        val issue = finding()
        val node = DefaultMutableTreeNode(issue)
        val redrawnOnEdt = CopyOnWriteArrayList<Boolean>()
        val model = object : DefaultTreeModel(DefaultMutableTreeNode().apply { add(node) }) {
            override fun nodeChanged(changed: TreeNode?) {
                redrawnOnEdt.add(ApplicationManager.getApplication().isDispatchThread)
                super.nodeChanged(changed)
            }
        }
        runOnEdtInAnyModality { manager.getScanTree().model = model }
        val invalidIssue = issue.copy(isInvalid = true)

        whileEdtIsHeld {
            manager.updateScanNode(node, invalidIssue)
            // The document listener reads the finding right after this call, so the change cannot wait for the EDT.
            assertThat(node.userObject).isSameAs(invalidIssue)
            assertThat(redrawnOnEdt).isEmpty()
        }

        // Queued after the redraw that the update sent to the EDT, so it runs after that redraw.
        runOnEdtInAnyModality {}
        assertThat(redrawnOnEdt).containsExactly(true)
    }

    @Test
    fun `a node update changes the finding when the tree model cannot redraw one node`() {
        val manager = managerWithResultsView()
        val issue = finding()
        val node = DefaultMutableTreeNode(issue)
        // Only a DefaultTreeModel can redraw one node, so the manager skips the redraw for this model.
        val model: TreeModel = object : TreeModel by DefaultTreeModel(DefaultMutableTreeNode().apply { add(node) }) {}
        runOnEdtInAnyModality { manager.getScanTree().model = model }
        val invalidIssue = issue.copy(isInvalid = true)

        manager.updateScanNode(node, invalidIssue)

        // Queued after the redraw that the update sent to the EDT, so the skipped redraw has run by then.
        runOnEdtInAnyModality {}
        assertThat(node.userObject).isSameAs(invalidIssue)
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

    // A manager whose results view is already built on the EDT, as it is after a scan has started.
    private fun managerWithResultsView(): CodeWhispererCodeScanManager {
        val manager = newScanManager()
        manager.showScanInProgress()
        // Queued after the change that showScanInProgress sent to the EDT, so the results view exists after it.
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
        texts(manager.getResultsView())
    }

    // Runs [action] on the test thread while a task holds the EDT for at most EDT_HOLD_SECONDS. If [action] returns in
    // that time, nothing it sends to the EDT runs before it returns. An [action] that waits on the EDT returns after
    // the hold ends, so the next assertion fails instead of the test hanging.
    private fun whileEdtIsHeld(action: () -> Unit) {
        val edtHeld = CountDownLatch(1)
        val releaseEdt = CountDownLatch(1)
        ApplicationManager.getApplication().invokeLater({
            edtHeld.countDown()
            releaseEdt.await(EDT_HOLD_SECONDS, TimeUnit.SECONDS)
        }, ModalityState.any())
        try {
            assertThat(edtHeld.await(EDT_HOLD_SECONDS, TimeUnit.SECONDS)).isTrue()
            action()
        } finally {
            releaseEdt.countDown()
        }
    }

    private fun runOnEdtInAnyModality(action: () -> Unit) = ApplicationManager.getApplication().invokeAndWait({ action() }, ModalityState.any())

    private fun newScanManager(scanProject: Project = project): CodeWhispererCodeScanManager {
        val scope = CoroutineScope(SupervisorJob())
        Disposer.register(disposableRule.disposable) { scope.cancel() }
        return CodeWhispererCodeScanManager(scanProject, scope).also { Disposer.register(disposableRule.disposable, it) }
    }

    // createCodeScanIssue() points at lines 10-15, so the file needs at least that many lines.
    private fun finding(): CodeWhispererCodeScanIssue {
        val text = (1..LINE_COUNT).joinToString("\n") { "val value$it = performOperation($it)" }
        return createCodeScanIssue(project, projectRule.fixture.addFileToProject("reviewed.txt", text).virtualFile)
    }

    private companion object {
        const val EDT_HOLD_SECONDS = 10L
        const val LINE_COUNT = 20
    }
}
