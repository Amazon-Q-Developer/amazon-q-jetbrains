// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.cwc.controller

import com.intellij.ide.BrowserUtil
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.replaceService
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import software.amazon.awssdk.services.codewhispererruntime.model.ChatInteractWithMessageEvent
import software.amazon.q.jetbrains.utils.rules.NotificationListenerRule
import software.amazon.q.resources.AwsCoreBundle
import software.aws.toolkits.jetbrains.services.amazonq.apps.AmazonQAppInitContext
import software.aws.toolkits.jetbrains.services.codewhisperer.credentials.CodeWhispererClientAdaptor
import software.aws.toolkits.jetbrains.services.cwc.messages.IncomingCwcMessage
import software.aws.toolkits.jetbrains.services.cwc.messages.LinkType

class ChatControllerTest {
    @Rule
    @JvmField
    val projectRule = ProjectRule()

    @Rule
    @JvmField
    val disposableRule = DisposableRule()

    @Rule
    @JvmField
    val notificationListener = NotificationListenerRule(projectRule, disposableRule.disposable)

    private val openedLinks = mutableListOf<String>()
    private val clientAdaptor = mockk<CodeWhispererClientAdaptor>(relaxed = true)
    private lateinit var controller: ChatController

    @Before
    fun setUp() {
        mockkStatic(BrowserUtil::class)
        every { BrowserUtil.browse(any<String>()) } answers { openedLinks += firstArg<String>() }
        projectRule.project.replaceService(CodeWhispererClientAdaptor::class.java, clientAdaptor, disposableRule.disposable)

        val context = mockk<AmazonQAppInitContext>(relaxed = true)
        every { context.project } returns projectRule.project
        controller = ChatController(context)
    }

    @After
    fun tearDown() {
        unmockkStatic(BrowserUtil::class)
    }

    @Test
    fun `link click opens an https link in the browser and records the interaction`() {
        runBlocking { controller.processLinkClick(linkClicked("https://example.com/docs")) }

        assertThat(openedLinks).containsExactly("https://example.com/docs")
        assertThat(notificationListener.notifications).isEmpty()
        verify(exactly = 1) { clientAdaptor.sendChatInteractWithMessageTelemetry(any<ChatInteractWithMessageEvent>()) }
    }

    @Test
    fun `link click does not open a file link, tells the user and still records the interaction`() {
        runBlocking { controller.processLinkClick(linkClicked("file:///etc/hosts")) }

        assertThat(openedLinks).isEmpty()
        assertThat(notificationListener.notifications.map { it.content }).containsExactly(AwsCoreBundle.message("general.link_not_opened"))
        verify(exactly = 1) { clientAdaptor.sendChatInteractWithMessageTelemetry(any<ChatInteractWithMessageEvent>()) }
    }

    private fun linkClicked(link: String) = IncomingCwcMessage.ClickedLink(
        type = LinkType.BodyLink,
        tabId = "tab-1",
        messageId = "message-1",
        link = link,
    )
}
