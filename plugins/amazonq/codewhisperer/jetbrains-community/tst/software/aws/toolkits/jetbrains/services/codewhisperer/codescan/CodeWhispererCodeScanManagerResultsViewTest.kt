// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.codescan

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Scans start, stop and fail on background threads, and the results view is a Swing component. These tests make those
 * view changes from the test thread, then check that the EDT builds the view, that an open modal dialog does not hold
 * the build back, and that a change queued before the project is disposed builds nothing.
 */
class CodeWhispererCodeScanManagerResultsViewTest : CodeWhispererCodeScanTestBase(CodeInsightTestFixtureRule()) {

    @Test
    fun `showing a scan in progress builds the results view on the EDT`() {
        assertResultsViewBuiltOnEdt { manager -> manager.showScanInProgress() }
    }

    @Test
    fun `showing a scan stopping builds the results view on the EDT`() {
        assertResultsViewBuiltOnEdt { manager -> manager.showScanStopping() }
    }

    @Test
    fun `a failed scan builds the results view on the EDT`() {
        assertResultsViewBuiltOnEdt { manager -> failScan(manager) }
    }

    @Test
    fun `a cancelled scan builds the results view on the EDT`() {
        val cancelledScan = Job().apply { cancel() }
        assertResultsViewBuiltOnEdt { manager ->
            manager.handleException(cancelledScan, CancellationException("scan cancelled"), CodeWhispererConstants.CodeAnalysisScope.FILE)
        }
    }

    @Test
    fun `a scan error builds the results view on the EDT`() {
        assertResultsViewBuiltOnEdt { manager -> manager.handleError(EmptyCoroutineContext, NoClassDefFoundError("missing class")) }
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

    private fun failScan(manager: CodeWhispererCodeScanManager) {
        manager.handleException(EmptyCoroutineContext, IllegalStateException("scan failed"), CodeWhispererConstants.CodeAnalysisScope.FILE)
    }

    private fun assertResultsViewBuiltOnEdt(viewChange: (CodeWhispererCodeScanManager) -> Unit) {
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
    }

    // Runs [action] on the test thread while a task holds the EDT, so nothing that [action] sends to the EDT runs yet.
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

    private companion object {
        const val EDT_HOLD_SECONDS = 10L
    }
}
