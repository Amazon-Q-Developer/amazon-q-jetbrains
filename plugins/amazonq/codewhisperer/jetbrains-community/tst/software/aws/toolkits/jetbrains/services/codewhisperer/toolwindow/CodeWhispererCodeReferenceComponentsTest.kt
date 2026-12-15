// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.toolwindow

import com.intellij.ide.BrowserUtil
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.UIUtil
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import software.amazon.q.jetbrains.utils.rules.NotificationListenerRule
import software.amazon.q.jetbrains.utils.rules.PythonCodeInsightTestFixtureRule
import software.amazon.q.resources.AwsCoreBundle
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.textDocument.InlineCompletionReference
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.textDocument.InlineCompletionReferencePosition
import java.util.concurrent.CopyOnWriteArrayList

class CodeWhispererCodeReferenceComponentsTest {
    @Rule
    @JvmField
    val projectRule = PythonCodeInsightTestFixtureRule()

    @Rule
    @JvmField
    val disposableRule = DisposableRule()

    @Rule
    @JvmField
    val notificationListener = NotificationListenerRule(projectRule, disposableRule.disposable)

    private val openedLinks = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        mockkStatic(BrowserUtil::class)
        every { BrowserUtil.browse(any<String>()) } answers { openedLinks += firstArg<String>() }
    }

    @After
    fun tearDown() {
        unmockkStatic(BrowserUtil::class)
    }

    @Test
    fun `repository link of a code reference opens an https url`() {
        clickRepositoryLink("https://example.com/repository")

        assertThat(openedLinks).containsExactly("https://example.com/repository")
        assertThat(notificationListener.notifications).isEmpty()
    }

    @Test
    fun `repository link of a code reference does not open a file url and tells the user`() {
        clickRepositoryLink("file:///etc/hosts")

        assertThat(openedLinks).isEmpty()
        assertThat(notificationListener.notifications.map { it.content }).containsExactly(AwsCoreBundle.message("general.link_not_opened"))
    }

    private fun clickRepositoryLink(url: String) = runInEdtAndWait {
        val reference = InlineCompletionReference(
            referenceName = REPOSITORY_NAME,
            referenceUrl = url,
            licenseName = "MIT",
            position = InlineCompletionReferencePosition(),
        )
        val panel = CodeWhispererCodeReferenceComponents(projectRule.project).codeReferenceRecordPanel(reference, null, null)

        UIUtil.findComponentsOfType(panel, ActionLink::class.java).single { it.text == REPOSITORY_NAME }.doClick()
    }

    private companion object {
        const val REPOSITORY_NAME = "example/repository"
    }
}
