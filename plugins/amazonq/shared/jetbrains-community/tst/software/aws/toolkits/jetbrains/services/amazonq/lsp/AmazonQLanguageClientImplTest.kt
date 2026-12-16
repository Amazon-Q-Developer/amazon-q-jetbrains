// Copyright 2025 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0
@file:Suppress("BannedImports")

package software.aws.toolkits.jetbrains.services.amazonq.lsp

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.ToNumberPolicy
import com.intellij.ide.BrowserUtil
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.testFramework.ApplicationExtension
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkStatic
import io.mockk.verify
import migration.software.amazon.q.jetbrains.settings.AwsSettings
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.ConfigurationParams
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.ShowDocumentParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import software.amazon.awssdk.services.toolkittelemetry.model.MetricUnit
import software.amazon.q.core.telemetry.DefaultMetricEvent
import software.amazon.q.core.telemetry.MetricEvent
import software.amazon.q.core.utils.test.aString
import software.amazon.q.jetbrains.core.credentials.AwsBearerTokenConnection
import software.amazon.q.jetbrains.core.credentials.ToolkitConnectionManager
import software.amazon.q.jetbrains.core.credentials.logoutFromSsoConnection
import software.amazon.q.jetbrains.core.credentials.pinning.QConnection
import software.amazon.q.jetbrains.services.telemetry.TelemetryService
import software.amazon.q.jetbrains.utils.notify
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.credentials.ConnectionMetadata
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.credentials.SsoProfileData
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.window.ShowNotificationContent
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.window.ShowNotificationParams
import software.aws.toolkits.jetbrains.services.amazonq.profile.QRegionProfileManager
import software.aws.toolkits.jetbrains.services.codewhisperer.customization.CodeWhispererCustomization
import software.aws.toolkits.jetbrains.services.codewhisperer.customization.CodeWhispererModelConfigurator
import software.aws.toolkits.jetbrains.settings.CodeWhispererSettings
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import kotlin.random.Random
import kotlin.random.nextInt

private const val NOTIFICATION_UTILS = "software.amazon.q.jetbrains.utils.NotificationUtilsKt"
private const val TOOLKIT_AUTH_MANAGER = "software.amazon.q.jetbrains.core.credentials.ToolkitAuthManagerKt"

@ExtendWith(ApplicationExtension::class)
class AmazonQLanguageClientImplTest {
    private val project: Project = mockk(relaxed = true)
    private val sut = AmazonQLanguageClientImpl(project)

    @Test
    fun `telemetryEvent handles basic event with name and data`() {
        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val builderCaptor = slot<MetricEvent.Builder.() -> Unit>()
        every { telemetryService.record(project, capture(builderCaptor)) } returns Unit

        val event = mapOf(
            "name" to "test_event",
            "data" to mapOf(
                "key1" to "value1",
                "key2" to 42
            )
        )

        sut.telemetryEvent(event)

        val builder = DefaultMetricEvent.builder()
        builderCaptor.captured.invoke(builder)

        val metricEvent = builder.build()
        val datum = metricEvent.data.first()

        assertThat(datum.name).isEqualTo("test_event")
        assertThat(datum.metadata).contains(
            entry("key1", "value1"),
            entry("key2", "42")
        )
    }

    @Test
    fun `telemetryEvent handles null`() {
        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val builderCaptor = slot<MetricEvent.Builder.() -> Unit>()
        every { telemetryService.record(project, capture(builderCaptor)) } returns Unit

        val event = mapOf(
            "name" to "test_event",
            "data" to mapOf(
                "key1" to null,
            )
        )

        sut.telemetryEvent(event)

        val builder = DefaultMetricEvent.builder()
        builderCaptor.captured.invoke(builder)

        val metricEvent = builder.build()
        val datum = metricEvent.data.first()

        assertThat(datum.name).isEqualTo("test_event")
        assertThat(datum.metadata).contains(
            entry("key1", "null"),
        )
    }

    @Test
    fun `telemetryEvent handles event with result field`() {
        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val builderCaptor = slot<MetricEvent.Builder.() -> Unit>()
        every { telemetryService.record(project, capture(builderCaptor)) } returns Unit

        val event = mapOf(
            "name" to "test_event",
            "result" to "success",
            "data" to mapOf(
                "key1" to "value1"
            )
        )

        sut.telemetryEvent(event)

        val builder = DefaultMetricEvent.builder()
        builderCaptor.captured.invoke(builder)

        val metricEvent = builder.build()
        val datum = metricEvent.data.first()

        assertThat(datum.name).isEqualTo("test_event")
        assertThat(datum.metadata).contains(
            entry("key1", "value1"),
            entry("result", "success")
        )
    }

    @Test
    fun `telemetryEvent uses custom unit value when provided`() {
        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val builderCaptor = slot<MetricEvent.Builder.() -> Unit>()
        every { telemetryService.record(project, capture(builderCaptor)) } returns Unit

        val event = mapOf(
            "name" to "test_event",
            "unit" to "Bytes",
            "data" to mapOf(
                "key1" to "value1"
            )
        )

        sut.telemetryEvent(event)

        val builder = DefaultMetricEvent.builder()
        builderCaptor.captured.invoke(builder)

        val metricEvent = builder.build()
        val datum = metricEvent.data.first()

        assertThat(datum.unit).isEqualTo(MetricUnit.BYTES)
        assertThat(datum.metadata).contains(entry("key1", "value1"))
    }

    @Test
    fun `telemetryEvent uses custom value when provided`() {
        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val builderCaptor = slot<MetricEvent.Builder.() -> Unit>()
        every { telemetryService.record(project, capture(builderCaptor)) } returns Unit

        val event = mapOf(
            "name" to "test_event",
            "value" to 2.5,
            "data" to mapOf(
                "key1" to "value1"
            )
        )

        sut.telemetryEvent(event)

        val builder = DefaultMetricEvent.builder()
        builderCaptor.captured.invoke(builder)

        val metricEvent = builder.build()
        val datum = metricEvent.data.first()

        assertThat(datum.value).isEqualTo(2.5)
        assertThat(datum.metadata).contains(entry("key1", "value1"))
    }

    @Test
    fun `telemetryEvent uses custom passive value when provided`() {
        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val builderCaptor = slot<MetricEvent.Builder.() -> Unit>()
        every { telemetryService.record(project, capture(builderCaptor)) } returns Unit

        val event = mapOf(
            "name" to "test_event",
            "passive" to true,
            "data" to mapOf(
                "key1" to "value1"
            )
        )

        sut.telemetryEvent(event)

        val builder = DefaultMetricEvent.builder()
        builderCaptor.captured.invoke(builder)

        val metricEvent = builder.build()
        val datum = metricEvent.data.first()

        assertThat(datum.passive).isTrue()
        assertThat(datum.metadata).contains(entry("key1", "value1"))
    }

    @Test
    fun `telemetryEvent ignores event without name`() {
        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val event = mapOf(
            "data" to mapOf(
                "key1" to "value1"
            )
        )

        sut.telemetryEvent(event)

        verify(exactly = 0) {
            telemetryService.record(project, any())
        }
    }

    @Test
    fun `telemetryEvent ignores event without data`() {
        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val event = mapOf(
            "name" to "test_event"
        )

        sut.telemetryEvent(event)

        verify(exactly = 0) {
            telemetryService.record(project, any())
        }
    }

    @Test
    fun `telemetryEvent uses default values when not provided`() {
        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val builderCaptor = slot<MetricEvent.Builder.() -> Unit>()
        every { telemetryService.record(project, capture(builderCaptor)) } returns Unit

        val event = mapOf(
            "name" to "test_event",
            "data" to mapOf(
                "key1" to "value1"
            )
        )

        sut.telemetryEvent(event)

        val builder = DefaultMetricEvent.builder()
        builderCaptor.captured.invoke(builder)

        val metricEvent = builder.build()
        val datum = metricEvent.data.first()

        assertThat(datum.unit).isEqualTo(MetricUnit.NONE)
        assertThat(datum.value).isEqualTo(1.0)
        assertThat(datum.passive).isFalse()
        assertThat(datum.metadata).contains(entry("key1", "value1"))
    }

    @Test
    fun `test GSON deserialization behavior for telemetryEvent`() {
        val gson = GsonBuilder()
            .setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE)
            .create()

        val jsonString = """
        {
            "name": "test_event",
            "value": 3.0,
            "passive": true,
            "unit": "Milliseconds",
            "data": {
                "key1": "value1"
            }
        }
        """.trimIndent()

        val result = gson.fromJson(jsonString, Map::class.java)

        val telemetryService = mockk<TelemetryService>(relaxed = true)
        mockkObject(TelemetryService)
        every { TelemetryService.getInstance() } returns telemetryService

        val builderCaptor = slot<MetricEvent.Builder.() -> Unit>()
        every { telemetryService.record(project, capture(builderCaptor)) } returns Unit

        sut.telemetryEvent(result)

        val builder = DefaultMetricEvent.builder()
        builderCaptor.captured.invoke(builder)

        val metricEvent = builder.build()
        val datum = metricEvent.data.first()

        assertThat(datum.passive).isTrue()
        assertThat(datum.unit).isEqualTo(MetricUnit.MILLISECONDS)
        assertThat(datum.value).isEqualTo(3.0)
        assertThat(datum.metadata).contains(entry("key1", "value1"))
    }

    @Test
    fun `getConnectionMetadata returns connection metadata with start URL for bearer token connection`() {
        val mockConnectionManager = mockk<ToolkitConnectionManager>()
        every { project.service<ToolkitConnectionManager>() } returns mockConnectionManager

        val expectedStartUrl = "https://test.aws.com"
        val mockConnection = mockk<AwsBearerTokenConnection> {
            every { startUrl } returns expectedStartUrl
        }

        every { mockConnectionManager.activeConnectionForFeature(QConnection.getInstance()) } returns mockConnection

        assertThat(sut.getConnectionMetadata().get())
            .isEqualTo(ConnectionMetadata(SsoProfileData(expectedStartUrl)))
    }

    @Test
    fun `getConnectionMetadata returns empty start URL when no active connection`() {
        val mockConnectionManager = mockk<ToolkitConnectionManager>()
        every { project.service<ToolkitConnectionManager>() } returns mockConnectionManager

        every { mockConnectionManager.activeConnectionForFeature(QConnection.getInstance()) } returns null

        assertThat(sut.getConnectionMetadata().get())
            .isEqualTo(null)
    }

    @Test
    fun `configuration null if no attributes requested`() {
        assertThat(sut.configuration(configurationParams()).get()).isNull()
    }

    @Test
    fun `configuration for codeWhisperer respects opt-out`() {
        CodeWhispererSettings.getInstance().toggleMetricOptIn(false)
        CodeWhispererSettings.getInstance().toggleWorkspaceContextEnabled(true)
        assertThat(sut.configuration(configurationParams("aws.codeWhisperer")).get())
            .singleElement()
            .isEqualTo(
                CodeWhispererLspConfiguration(
                    shouldShareData = false,
                    shouldShareCodeReferences = false,
                    shouldEnableWorkspaceContext = true
                )
            )
    }

    @Test
    fun `configuration for codeWhisperer respects opt-in`() {
        CodeWhispererSettings.getInstance().toggleMetricOptIn(true)
        CodeWhispererSettings.getInstance().toggleWorkspaceContextEnabled(true)
        assertThat(sut.configuration(configurationParams("aws.codeWhisperer")).get())
            .singleElement()
            .isEqualTo(
                CodeWhispererLspConfiguration(
                    shouldShareData = true,
                    shouldShareCodeReferences = false,
                    shouldEnableWorkspaceContext = true
                )
            )
    }

    @Test
    fun `configuration for workspace context respects opt-in`() {
        CodeWhispererSettings.getInstance().toggleWorkspaceContextEnabled(false)
        assertThat(sut.configuration(configurationParams("aws.codeWhisperer")).get())
            .singleElement()
            .isEqualTo(
                CodeWhispererLspConfiguration(
                    shouldShareData = true,
                    shouldShareCodeReferences = false,
                    shouldEnableWorkspaceContext = false
                )
            )
    }

    @Test
    fun `configuration empty if attributes unknown`() {
        CodeWhispererSettings.getInstance().toggleMetricOptIn(true)
        assertThat(sut.configuration(configurationParams("something random")).get()).isEmpty()
    }

    @Test
    fun `Gson serializes CodeWhispererLspConfiguration serializes correctly`() {
        val sut = CodeWhispererLspConfiguration(
            shouldShareData = true,
            shouldShareCodeReferences = true
        )
        assertThat(Gson().toJson(sut)).isEqualToIgnoringWhitespace(
            // language=JSON
            """
                {
                    "shareCodeWhispererContentWithAWS": true,
                    "includeSuggestionsWithCodeReferences": true
                }
            """.trimIndent()
        )
    }

    @Test
    fun `configuration for Amazon Q respects IDE settings`(@TestDisposable disposable: Disposable) {
        // Mock ToolkitConnectionManager
        val mockConnectionManager = mockk<ToolkitConnectionManager>()
        every { project.service<ToolkitConnectionManager>() } returns mockConnectionManager

        val telemetryEnabled = Random.nextBoolean()
        val customizationArn = aString()

        val indexSize = Random.nextInt(CodeWhispererSettings.CONTEXT_INDEX_SIZE)

        val mockQSettings = mockk<CodeWhispererSettings> {
            every { isProjectContextEnabled() } returns false
            every { getProjectContextIndexMaxSize() } returns indexSize
        }
        mockkObject(CodeWhispererSettings.Companion)
        every { CodeWhispererSettings.getInstance() } returns mockQSettings

        // Mock CodeWhispererModelConfigurator
        val mockConfigurator = mockk<CodeWhispererModelConfigurator> {
            every { activeCustomization(project) } returns CodeWhispererCustomization(
                arn = customizationArn,
                name = "name",
                description = "description",
            )
        }
        ApplicationManager.getApplication().replaceService(CodeWhispererModelConfigurator::class.java, mockConfigurator, disposable)

        // Mock AWS Settings
        AwsSettings.getInstance().isTelemetryEnabled = telemetryEnabled

        assertThat(sut.configuration(configurationParams("aws.q")).get())
            .singleElement()
            .isEqualTo(
                AmazonQLspConfiguration(
                    optOutTelemetry = !telemetryEnabled,
                    customization = customizationArn,
                    projectContext = ProjectContextConfiguration(
                        localIndexing = LocalIndexingConfiguration(
                            maxIndexSizeMB = indexSize,
                        )
                    )
                )
            )
    }

    @Test
    fun `Gson serializes AmazonQLspConfiguration correctly`() {
        val sut = AmazonQLspConfiguration(
            optOutTelemetry = true,
            enableTelemetryEvents = true,
            customization = "arn",
        )

        assertThat(Gson().toJson(sut)).isEqualToIgnoringWhitespace(
            // language=JSON
            """
            {
                "optOutTelemetry": true,
                "enableTelemetryEventsToDestination": true,
                "customization": "arn"
            }
            """.trimIndent()
        )
    }

    @Test
    fun `showMessageRequest closes the notification when an action is chosen`() {
        val actions = slot<Collection<AnAction>>()
        mockkStatic(NOTIFICATION_UTILS)
        try {
            every { notify(any(), any(), any(), any(), capture(actions)) } returns Unit

            val allow = MessageActionItem("Allow")
            val deny = MessageActionItem("Deny")
            val result = sut.showMessageRequest(
                ShowMessageRequestParams(listOf(allow, deny)).apply {
                    type = MessageType.Info
                    message = "Start MCP servers in this folder?"
                }
            )

            val notification = Notification("test", "title", "content", NotificationType.INFORMATION)
            val action = actions.captured.filterIsInstance<NotificationAction>().single { it.templateText == "Deny" }
            action.actionPerformed(mockk<AnActionEvent>(relaxed = true), notification)

            assertThat(notification.isExpired).isTrue()
            assertThat(result.getNow(null)).isEqualTo(deny)
        } finally {
            unmockkStatic(NOTIFICATION_UTILS)
        }
    }

    @Test
    fun `showDocument opens an external https uri in the browser`() {
        mockkStatic(BrowserUtil::class)
        try {
            every { BrowserUtil.open(any()) } just Runs

            val result = sut.showDocument(externalDocument("https://example.com/docs"))

            assertThat(result).isCompletedWithValueMatching { it.isSuccess }
            verify(exactly = 1) { BrowserUtil.open("https://example.com/docs") }
        } finally {
            unmockkStatic(BrowserUtil::class)
        }
    }

    @ParameterizedTest
    @CsvSource("file:///etc/hosts, file", "myapp://open?item=1, myapp", "docs/page.html, none")
    fun `showDocument does not open an external uri that is not a web url and logs only its scheme`(uri: String, scheme: String) {
        mockkStatic(BrowserUtil::class)
        try {
            every { BrowserUtil.open(any()) } just Runs

            val warnings = warningsLoggedDuring {
                val result = sut.showDocument(externalDocument(uri))
                assertThat(result).isCompletedWithValueMatching { !it.isSuccess }
            }

            verify(exactly = 0) { BrowserUtil.open(any()) }
            assertThat(warnings).containsExactly("Did not open an external document that is not a web URL, URI scheme: $scheme")
        } finally {
            unmockkStatic(BrowserUtil::class)
        }
    }

    @Test
    fun `showDocument logs nothing when it opens an external https uri`() {
        mockkStatic(BrowserUtil::class)
        try {
            every { BrowserUtil.open(any()) } just Runs

            val warnings = warningsLoggedDuring { sut.showDocument(externalDocument("https://example.com/docs")) }

            assertThat(warnings).isEmpty()
        } finally {
            unmockkStatic(BrowserUtil::class)
        }
    }

    private fun externalDocument(uri: String) = ShowDocumentParams(uri).apply { external = true }

    // Tests run with the JUL provider of SLF4J, so the WARN lines of AmazonQLanguageClientImpl reach this JUL logger.
    private fun warningsLoggedDuring(block: () -> Unit): List<String> {
        val records = CopyOnWriteArrayList<LogRecord>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                records += record
            }

            override fun flush() {}

            override fun close() {}
        }
        val logger = java.util.logging.Logger.getLogger(AmazonQLanguageClientImpl::class.java.name)
        logger.addHandler(handler)
        try {
            block()
        } finally {
            logger.removeHandler(handler)
        }
        return records.filter { it.level == Level.WARNING }.map { it.message }
    }

    private fun configurationParams(vararg attributes: String) = ConfigurationParams(
        attributes.map {
            ConfigurationItem().apply {
                section = it
            }
        }
    )

    /**
     * The runtime does not deliver the server's notification id verbatim -- RouterByServerName replaces
     * it with base64 of {"serverName":...,"id":...} so followups can be routed back. Tests must send
     * what the client actually receives, or they pass against a shape that never reaches production.
     */
    private fun routedId(id: String): String =
        Base64.getEncoder().encodeToString("""{"serverName":"Server","id":"$id"}""".toByteArray())

    private fun blockedNotification(id: String?, text: String?, title: String? = "Amazon Q Developer") =
        ShowNotificationParams(id = id, type = 1, content = ShowNotificationContent(title = title, text = text))

    @Test
    fun `showNotification records the block when the routed id matches`() {
        val profileManager = spyk(QRegionProfileManager())
        mockkObject(QRegionProfileManager)
        every { QRegionProfileManager.getInstance() } returns profileManager

        sut.showNotification(blockedNotification(routedId("qDevPluginAccessBlocked"), "Visit https://kiro.dev/"))

        // Stored verbatim: it is the service's own copy and the only thing telling the user what to do.
        assertThat(profileManager.qDevAccessBlockedMessage).isEqualTo("Visit https://kiro.dev/")
    }

    @Test
    fun `showNotification signs out of the blocked connection without the SSO portal logout`() {
        val profileManager = spyk(QRegionProfileManager())
        mockkObject(QRegionProfileManager)
        every { QRegionProfileManager.getInstance() } returns profileManager
        val mockConnectionManager = mockk<ToolkitConnectionManager>()
        every { project.service<ToolkitConnectionManager>() } returns mockConnectionManager
        val mockConnection = mockk<AwsBearerTokenConnection>(relaxed = true)
        every { mockConnectionManager.activeConnectionForFeature(QConnection.getInstance()) } returns mockConnection
        mockkStatic(TOOLKIT_AUTH_MANAGER)
        try {
            every { logoutFromSsoConnection(any(), any(), any(), any()) } just Runs

            sut.showNotification(blockedNotification(routedId("qDevPluginAccessBlocked"), "Visit https://kiro.dev/"))

            // The sign-out is posted to the EDT, so it can finish after showNotification returns.
            verify(exactly = 1, timeout = 5_000) { logoutFromSsoConnection(project, mockConnection, false, any()) }
        } finally {
            unmockkStatic(TOOLKIT_AUTH_MANAGER)
        }
    }

    @Test
    fun `showNotification ignores an unrelated error notification that shares the title`() {
        val profileManager = spyk(QRegionProfileManager())
        mockkObject(QRegionProfileManager)
        every { QRegionProfileManager.getInstance() } returns profileManager

        // Regression guard for the removed title matching. Acting on this notification signs the user
        // out, so a lookalike must not match -- "Amazon Q Developer" is a plausible title for any future
        // error the server sends, and matching it would sign out a working user.
        sut.showNotification(blockedNotification(routedId("someOtherNotification"), "Something else failed"))

        assertThat(profileManager.qDevAccessBlockedMessage).isNull()
    }

    @Test
    fun `showNotification ignores a notification with no id`() {
        val profileManager = spyk(QRegionProfileManager())
        mockkObject(QRegionProfileManager)
        every { QRegionProfileManager.getInstance() } returns profileManager

        sut.showNotification(blockedNotification(null, "Visit https://kiro.dev/"))

        assertThat(profileManager.qDevAccessBlockedMessage).isNull()
    }

    @Test
    fun `showNotification does not record a block with no message`() {
        val profileManager = spyk(QRegionProfileManager())
        mockkObject(QRegionProfileManager)
        every { QRegionProfileManager.getInstance() } returns profileManager

        // Signing the user out with no explanation to show would be strictly worse than doing nothing.
        sut.showNotification(blockedNotification(routedId("qDevPluginAccessBlocked"), "   "))

        assertThat(profileManager.qDevAccessBlockedMessage).isNull()
    }
}
