// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.webview

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.intellij.ide.BrowserUtil
import com.intellij.ui.jcef.JBCefJSQuery
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import software.amazon.q.jetbrains.utils.rules.NotificationListenerRule
import software.amazon.q.resources.AwsCoreBundle
import software.aws.toolkits.jetbrains.services.amazonq.AmazonQTestBase
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.chat.CHAT_LINK_CLICK
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Function

class BrowserConnectorLinkClickTest : AmazonQTestBase() {
    @Rule
    @JvmField
    val notificationListener = NotificationListenerRule(projectRule, disposableRule.disposable)

    private lateinit var browserConnector: BrowserConnector
    private val openedLinks = CopyOnWriteArrayList<String>()

    @Before
    override fun setup() {
        super.setup()
        browserConnector = BrowserConnector(project = project)

        mockkStatic(BrowserUtil::class)
        every { BrowserUtil.browse(any<String>()) } answers { openedLinks += firstArg<String>() }
    }

    @After
    fun tearDown() {
        unmockkStatic(BrowserUtil::class)
    }

    @Test
    fun `link click opens an https link in the browser`() {
        val link = "https://example.com/docs?page=1#intro"
        assertThat(openedLinksAfter(linkClickMessage(link))).containsExactly(link)
        assertThat(notificationListener.notifications).isEmpty()
    }

    @Test
    fun `link click does not open a file link and tells the user`() {
        assertThat(openedLinksAfter(linkClickMessage("file:///etc/hosts"))).isEmpty()
        assertThat(notificationContents()).containsExactly(AwsCoreBundle.message("general.link_not_opened"))
    }

    @Test
    fun `link click does not open a custom scheme link`() {
        assertThat(openedLinksAfter(linkClickMessage("myapp://open?item=1"))).isEmpty()
    }

    @Test
    fun `user guide message opens an https link in the browser`() {
        assertThat(openedLinksAfter(userGuideMessage("https://example.com/guide"))).containsExactly("https://example.com/guide")
    }

    @Test
    fun `user guide message does not open a file or custom scheme link and tells the user each time`() {
        assertThat(openedLinksAfter(userGuideMessage("file:///etc/hosts"), userGuideMessage("myapp://open"))).isEmpty()
        assertThat(notificationContents()).containsExactly(
            AwsCoreBundle.message("general.link_not_opened"),
            AwsCoreBundle.message("general.link_not_opened"),
        )
    }

    private fun notificationContents() = notificationListener.notifications.map { it.content }

    // Sends each message and then a last https link click; messages are handled in order, so the last one opening means all were handled.
    private fun openedLinksAfter(vararg messages: String): List<String> = runBlocking {
        val handler = slot<Function<String, JBCefJSQuery.Response>>()
        val query = mockk<JBCefJSQuery>(relaxed = true) {
            every { addHandler(capture(handler)) } just Runs
        }
        val browser = mockk<Browser> {
            every { receiveMessageQuery } returns query
        }

        val connection = launch { browserConnector.connect(browser, emptyList()) }
        try {
            withTimeout(TIMEOUT_MS) {
                while (!handler.isCaptured) yield()
                (messages.toList() + linkClickMessage(LAST_LINK)).forEach { handler.captured.apply(it) }
                while (LAST_LINK !in openedLinks) yield()
            }
        } finally {
            connection.cancel()
        }

        openedLinks - LAST_LINK
    }

    private fun linkClickMessage(link: String) = jacksonObjectMapper().writeValueAsString(
        mapOf("command" to CHAT_LINK_CLICK, "params" to mapOf("link" to link))
    )

    private fun userGuideMessage(link: String) = jacksonObjectMapper().writeValueAsString(
        mapOf("command" to "open-user-guide", "userGuideLink" to link)
    )

    companion object {
        private const val LAST_LINK = "https://example.com/last"
        private const val TIMEOUT_MS = 10_000L
    }
}
