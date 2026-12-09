// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonqCodeScan.controller

import com.intellij.ide.BrowserUtil
import com.intellij.testFramework.ProjectRule
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import software.aws.toolkits.jetbrains.services.amazonq.apps.AmazonQAppInitContext
import software.aws.toolkits.jetbrains.services.amazonqCodeScan.messages.IncomingCodeScanMessage

class CodeScanChatControllerTest {
    @Rule
    @JvmField
    val projectRule = ProjectRule()

    private val openedLinks = mutableListOf<String>()
    private lateinit var controller: CodeScanChatController

    @Before
    fun setUp() {
        mockkStatic(BrowserUtil::class)
        every { BrowserUtil.browse(any<String>()) } answers { openedLinks += firstArg<String>() }

        val context = mockk<AmazonQAppInitContext>(relaxed = true)
        every { context.project } returns projectRule.project
        controller = CodeScanChatController(context, mockk(relaxed = true))
    }

    @After
    fun tearDown() {
        unmockkStatic(BrowserUtil::class)
    }

    @Test
    fun `response body link click opens an https link in the browser`() {
        runBlocking { controller.processResponseBodyLinkClicked(linkClicked("https://example.com/docs")) }

        assertThat(openedLinks).containsExactly("https://example.com/docs")
    }

    @Test
    fun `response body link click does not open a file link`() {
        runBlocking { controller.processResponseBodyLinkClicked(linkClicked("file:///etc/hosts")) }

        assertThat(openedLinks).isEmpty()
    }

    private fun linkClicked(link: String) = IncomingCodeScanMessage.ResponseBodyLinkClicked(tabId = "tab-1", link = link)
}
