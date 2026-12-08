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
import org.junit.Test
import software.aws.toolkits.jetbrains.services.amazonq.AmazonQTestBase
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.chat.CHAT_LINK_CLICK
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Function

class BrowserConnectorLinkClickTest : AmazonQTestBase() {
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
        assertThat(clickLinks("https://example.com/docs?page=1#intro")).containsExactly("https://example.com/docs?page=1#intro")
    }

    @Test
    fun `link click does not open a file link`() {
        assertThat(clickLinks("file:///etc/hosts")).isEmpty()
    }

    @Test
    fun `link click does not open a custom scheme link`() {
        assertThat(clickLinks("myapp://open?item=1")).isEmpty()
    }

    // Sends each link click and then a last https click; messages are handled in order, so the last one opening means all were handled.
    private fun clickLinks(vararg links: String): List<String> = runBlocking {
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
                (links.toList() + LAST_LINK).forEach { handler.captured.apply(linkClickMessage(it)) }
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

    companion object {
        private const val LAST_LINK = "https://example.com/last"
        private const val TIMEOUT_MS = 10_000L
    }
}
