// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.amazon.q.jetbrains.utils

import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationType
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ProjectRule
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import software.amazon.q.jetbrains.utils.rules.NotificationListenerRule
import software.amazon.q.resources.AwsCoreBundle

class WebUrlUtilsNotificationTest {
    @Rule
    @JvmField
    val projectRule = ProjectRule()

    @Rule
    @JvmField
    val disposableRule = DisposableRule()

    @Rule
    @JvmField
    val projectNotifications = NotificationListenerRule(projectRule, disposableRule.disposable)

    @Rule
    @JvmField
    val applicationNotifications = NotificationListenerRule(disposableRule.disposable)

    private val openedLinks = mutableListOf<String>()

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
    fun `a refused link with a project shows one warning without the link`() {
        assertThat(browseIfWebUrl("file:///etc/private-notes.txt", projectRule.project)).isFalse()

        assertThat(openedLinks).isEmpty()
        val notification = projectNotifications.notifications.single()
        assertThat(notification.type).isEqualTo(NotificationType.WARNING)
        assertThat(notification.title).isEqualTo(AwsCoreBundle.message("aws.notification.title.amazonq"))
        assertThat(notification.content).isEqualTo(AwsCoreBundle.message("general.link_not_opened"))
        assertThat(notification.title + notification.content).doesNotContain("private-notes")
    }

    @Test
    fun `an opened link shows no notification`() {
        assertThat(browseIfWebUrl("https://example.com/docs", projectRule.project)).isTrue()

        assertThat(openedLinks).containsExactly("https://example.com/docs")
        assertThat(projectNotifications.notifications).isEmpty()
    }

    @Test
    fun `a null or blank link shows no notification`() {
        assertThat(browseIfWebUrl(null, projectRule.project)).isFalse()
        assertThat(browseIfWebUrl("", projectRule.project)).isFalse()
        assertThat(browseIfWebUrl("   ", projectRule.project)).isFalse()

        assertThat(projectNotifications.notifications).isEmpty()
        assertThat(applicationNotifications.notifications).isEmpty()
    }

    @Test
    fun `a refused link without a project shows no notification`() {
        assertThat(browseIfWebUrl("file:///etc/hosts")).isFalse()

        assertThat(openedLinks).isEmpty()
        assertThat(applicationNotifications.notifications).isEmpty()
    }
}
