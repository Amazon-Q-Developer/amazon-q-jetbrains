// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codemodernizer.controller

import com.intellij.ide.BrowserUtil
import com.intellij.testFramework.DisposableRule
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
import software.amazon.q.jetbrains.utils.rules.NotificationListenerRule
import software.amazon.q.resources.AwsCoreBundle
import software.aws.toolkits.jetbrains.services.amazonq.apps.AmazonQAppInitContext
import software.aws.toolkits.jetbrains.services.codemodernizer.messages.IncomingCodeTransformMessage

class CodeTransformChatControllerTest {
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
    private lateinit var controller: CodeTransformChatController

    @Before
    fun setUp() {
        mockkStatic(BrowserUtil::class)
        every { BrowserUtil.browse(any<String>()) } answers { openedLinks += firstArg<String>() }

        val context = mockk<AmazonQAppInitContext>(relaxed = true)
        every { context.project } returns projectRule.project
        controller = CodeTransformChatController(context, mockk(relaxed = true))
    }

    @After
    fun tearDown() {
        unmockkStatic(BrowserUtil::class)
    }

    @Test
    fun `body link click opens an https link in the browser`() {
        runBlocking { controller.processBodyLinkClicked(linkClicked("https://example.com/docs")) }

        assertThat(openedLinks).containsExactly("https://example.com/docs")
        assertThat(notificationListener.notifications).isEmpty()
    }

    @Test
    fun `body link click does not open a file link and tells the user`() {
        runBlocking { controller.processBodyLinkClicked(linkClicked("file:///etc/hosts")) }

        assertThat(openedLinks).isEmpty()
        assertThat(notificationListener.notifications.map { it.content }).containsExactly(AwsCoreBundle.message("general.link_not_opened"))
    }

    private fun linkClicked(link: String) = IncomingCodeTransformMessage.BodyLinkClicked(
        tabId = "tab-1",
        command = "response-body-link-click",
        messageId = null,
        link = link,
    )
}
