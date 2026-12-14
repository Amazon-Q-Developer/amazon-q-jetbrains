// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq

import com.intellij.ide.BrowserUtil
import com.intellij.testFramework.ApplicationRule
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
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

class QWebviewBrowserOpenUrlTest {
    @Rule
    @JvmField
    val application = ApplicationRule()

    private val openedLinks = CopyOnWriteArrayList<String>()

    // The constructor creates a JCEF browser, so the message handler runs on a mock that skips the constructor.
    private val browser = mockk<QWebviewBrowser> {
        every { handleBrowserMessage(any()) } answers { callOriginal() }
    }

    @Before
    fun setUp() {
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
    }

    @Test
    fun `openUrl message does not open a file link`() {
        browser.handleBrowserMessage(BrowserMessage.OpenUrl("file:///etc/hosts"))

        assertThat(openedLinks).isEmpty()
    }
}
