// Copyright 2024 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.amazon.q.jetbrains.core.notifications

import com.intellij.ide.BrowserUtil
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ApplicationExtension
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.runInEdtAndWait
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extension
import org.junit.jupiter.api.extension.RegisterExtension
import software.amazon.q.resources.AwsCoreBundle
import java.util.concurrent.CopyOnWriteArrayList

@ExtendWith(ApplicationExtension::class)
class NotificationManagerTest {

    val projectRule = ProjectRule()

    @JvmField
    @RegisterExtension
    val testExtension = object : Extension {
        fun getProject() = projectRule.project
    }

    @Test
    fun `If no follow-up actions, expand action is present`() {
        val sut = NotificationManager.createActions(projectRule.project, listOf(), "Dummy Test Action", "Dummy title")
        assertThat(sut).isNotNull
        assertThat(sut).hasSize(1)
        assertThat(sut.first().title).isEqualTo("More...")
    }

    @Test
    fun `Show Url action shows the option to learn more`() {
        val followupActions = NotificationFollowupActions(
            "UpdateExtension",
            NotificationFollowupActionsContent(NotificationActionDescription("title", null))
        )
        val sut = NotificationManager.createActions(projectRule.project, listOf(followupActions), "Dummy Test Action", "Dummy title")
        assertThat(sut).isNotNull
        assertThat(sut).hasSize(2)
        assertThat(sut.first().title).isEqualTo("Update")
        assertThat(sut[1].title).isEqualTo("More...")
    }

    @Test
    fun `More action opens an https link of a notification after the user confirms`() {
        val result = runMoreActionFor("https://example.com/notes")

        assertThat(result.openedLinks).containsExactly("https://example.com/notes")
        assertThat(result.notificationContents).isEmpty()
    }

    @Test
    fun `More action does not open a file link of a notification and shows a warning after the user confirms`() {
        val result = runMoreActionFor("file:///etc/hosts")

        assertThat(result.openedLinks).isEmpty()
        assertThat(result.notificationContents).containsExactly(AwsCoreBundle.message("general.link_not_opened"))
    }

    private data class MoreActionResult(val openedLinks: List<String>, val notificationContents: List<String>)

    private fun runMoreActionFor(url: String): MoreActionResult {
        val opened = CopyOnWriteArrayList<String>()
        val notificationContents = CopyOnWriteArrayList<String>()
        val showUrl = NotificationFollowupActions("ShowUrl", NotificationFollowupActionsContent(NotificationActionDescription("title", url)))
        val more = NotificationManager.createActions(projectRule.project, listOf(showUrl), "Dummy Test Action", "Dummy title")
            .single { it.title == AwsCoreBundle.message("general.more_dialog") }
        val listenerDisposable = Disposer.newDisposable()
        projectRule.project.messageBus.connect(listenerDisposable).subscribe(
            Notifications.TOPIC,
            object : Notifications {
                override fun notify(notification: Notification) {
                    notificationContents += notification.content
                }
            }
        )
        mockkStatic(BrowserUtil::class)
        // OK answers the "Learn more" question of the dialog.
        val previousDialog = TestDialogManager.setTestDialog(TestDialog.OK)
        try {
            every { BrowserUtil.browse(any<String>()) } answers { opened += firstArg<String>() }
            runInEdtAndWait { more.blockToExecute() }
        } finally {
            TestDialogManager.setTestDialog(previousDialog)
            unmockkStatic(BrowserUtil::class)
            Disposer.dispose(listenerDisposable)
        }
        return MoreActionResult(opened, notificationContents)
    }
}
