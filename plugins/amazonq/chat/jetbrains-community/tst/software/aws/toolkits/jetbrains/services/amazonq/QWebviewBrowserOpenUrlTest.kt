// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq

import com.intellij.ide.BrowserUtil
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ProjectRule
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import software.amazon.q.jetbrains.core.webview.BrowserMessage
import software.amazon.q.jetbrains.utils.rules.NotificationListenerRule
import software.amazon.q.resources.AwsCoreBundle
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

class QWebviewBrowserOpenUrlTest {
    @Rule
    @JvmField
    val projectRule = ProjectRule()

    @Rule
    @JvmField
    val disposableRule = DisposableRule()

    @Rule
    @JvmField
    val notificationListener = NotificationListenerRule(projectRule, disposableRule.disposable)

    private val openedLinks = CopyOnWriteArrayList<String>()

    // The constructor creates a JCEF browser, so the message handler runs on a mock that skips the constructor.
    private val browser = mockk<QWebviewBrowser> {
        every { handleBrowserMessage(any()) } answers { callOriginal() }
    }

    @Before
    fun setUp() {
        // The handler reads the project field, which the skipped constructor would have set.
        QWebviewBrowser::class.java.getDeclaredField("project").apply { isAccessible = true }.set(browser, projectRule.project)
        mockkStatic(BrowserUtil::class)
        every { BrowserUtil.browse(any<String>()) } answers { openedLinks += firstArg<String>() }
        every { BrowserUtil.browse(any<URI>()) } answers { openedLinks += firstArg<URI>().toString() }
    }

    @After
    fun tearDown() {
        unmockkStatic(BrowserUtil::class)
    }

    @Test
    fun `openUrl message opens an https link`() {
        browser.handleBrowserMessage(BrowserMessage.OpenUrl("https://example.com/docs"))

        assertThat(openedLinks).containsExactly("https://example.com/docs")
        assertThat(notificationListener.notifications).isEmpty()
    }

    @Test
    fun `openUrl message does not open a file link and tells the user`() {
        browser.handleBrowserMessage(BrowserMessage.OpenUrl("file:///etc/hosts"))

        assertThat(openedLinks).isEmpty()
        assertThat(notificationListener.notifications.map { it.content }).containsExactly(AwsCoreBundle.message("general.link_not_opened"))
    }
}
