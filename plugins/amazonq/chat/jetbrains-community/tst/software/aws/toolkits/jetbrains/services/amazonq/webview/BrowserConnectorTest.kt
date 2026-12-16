// Copyright 2024 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.webview

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.replaceService
import com.intellij.ui.jcef.JBCefJSQuery
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import software.amazon.q.jetbrains.utils.rules.NotificationListenerRule
import software.amazon.q.jetbrains.utils.satisfiesKt
import software.aws.toolkits.jetbrains.services.amazonq.AmazonQTestBase
import software.aws.toolkits.jetbrains.services.amazonq.apps.AmazonQApp
import software.aws.toolkits.jetbrains.services.amazonq.apps.AppConnection
import software.aws.toolkits.jetbrains.services.amazonq.commands.MessageTypeRegistry
import software.aws.toolkits.jetbrains.services.amazonq.messages.AmazonQMessage
import software.aws.toolkits.jetbrains.services.amazonq.messages.MessageConnector
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.CodeWhispererCodeScanIssue
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.CodeWhispererCodeScanManager
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.Description
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.Recommendation
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.SuggestedFix
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.utils.isRealPathInsideAny
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.utils.realContentRootPaths
import software.aws.toolkits.jetbrains.services.codewhisperer.util.CodeWhispererConstants
import software.aws.toolkits.jetbrains.settings.MeetQSettings
import software.aws.toolkits.resources.message
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Function

class BrowserConnectorTest : AmazonQTestBase() {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Rule
    @JvmField
    val notificationListener = NotificationListenerRule(projectRule, disposableRule.disposable)

    private lateinit var browserConnector: BrowserConnector
    private lateinit var mockCodeScanManager: CodeWhispererCodeScanManager
    private lateinit var mockLocalFileSystem: LocalFileSystem
    private lateinit var mockFileDocumentManager: FileDocumentManager
    private lateinit var fixture: CodeInsightTestFixture

    @Before
    override fun setup() {
        super.setup()
        fixture = projectRule.fixture

        mockCodeScanManager = mock()
        mockLocalFileSystem = mock()
        mockFileDocumentManager = mock()

        project.replaceService(CodeWhispererCodeScanManager::class.java, mockCodeScanManager, disposableRule.disposable)

        browserConnector = spy(BrowserConnector(project = project))
    }

    @Test
    fun `parseFindingsMessages should handle no additionalMessages`() {
        browserConnector.parseFindingsMessages("""""")

        verify(mockCodeScanManager, never()).addOnDemandIssues(any(), any(), any())
    }

    @Test
    fun `parseFindingsMessages should handle null additionalMessages`() {
        browserConnector.parseFindingsMessages(
            """
            {
              "additionalMessages": null
            }
            """.trimIndent()
        )

        verify(mockCodeScanManager, never()).addOnDemandIssues(any(), any(), any())
    }

    @Test
    fun `parseFindingsMessages should handle empty additionalMessages`() {
        browserConnector.parseFindingsMessages(
            """
            {
              "additionalMessages": []
            }
            """.trimIndent()
        )

        verify(mockCodeScanManager, never()).addOnDemandIssues(any(), any(), any())
    }

    @Test
    fun `parseFindingsMessages does not resolve the content roots for a reply without issue files`() {
        var rootLookups = 0
        mockkStatic(::realContentRootPaths)
        try {
            every { realContentRootPaths(any()) } answers {
                rootLookups++
                emptyList()
            }

            browserConnector.parseFindingsMessages(
                """
                {
                  "additionalMessages": []
                }
                """.trimIndent()
            )
        } finally {
            unmockkStatic(::realContentRootPaths)
        }

        assertThat(rootLookups).isZero()
        assertThat(notificationListener.notifications).isEmpty()
    }

    @Test
    fun `parseFindingsMessages does not resolve the content roots when every entry of the reply lists no issue file`() {
        val reply = """
            {
              "additionalMessages": [
                { "messageId": "first_codeReviewFindings", "body": "[]" },
                { "messageId": "second_displayFindings", "body": "[]" }
              ]
            }
        """.trimIndent()
        // The reply has entries, so only the check on their issue files can skip the content roots.
        assertThat(browserConnector.deserializeFindings(reply).map { it.body }).containsExactly(emptyList(), emptyList())
        var rootLookups = 0
        mockkStatic(::realContentRootPaths)
        try {
            every { realContentRootPaths(any()) } answers {
                rootLookups++
                emptyList()
            }

            browserConnector.parseFindingsMessages(reply)
        } finally {
            unmockkStatic(::realContentRootPaths)
        }

        assertThat(rootLookups).isZero()
        verify(mockCodeScanManager, never()).addOnDemandIssues(any(), any(), any())
    }

    @Test
    fun `parseFindingsMessages should filter messages with CODE_REVIEW_FINDINGS_SUFFIX`() {
        val findingsMessage = """
            {
                "additionalMessages": [
                    {
                        "messageId": "test_codeReviewFindings",
                        "body": "[{\"filePath\": \"/test/file.kt\", \"issues\": []}]"
                    },
                    {
                        "messageId": "other_message",
                        "body": "other content"
                    }
                ]
            }
        """.trimIndent()

        assertThat(browserConnector.deserializeFindings(findingsMessage))
            .singleElement()
            .satisfiesKt {
                assertThat(it.messageId).isEqualTo("test_codeReviewFindings")
                assertThat(it.body).singleElement()
                    .satisfiesKt { finding ->
                        assertThat(finding.filePath).isEqualTo("/test/file.kt")
                    }
            }
    }

    @Test
    fun `parseFindingsMessages should filter messages with DISPLAY_FINDINGS_SUFFIX`() {
        val findingsMessage = """
            {
                "additionalMessages": [
                    {
                        "messageId": "test_displayFindings",
                        "body": "[{\"filePath\": \"/test/file.kt\", \"issues\": []}]"
                    },
                    {
                        "messageId": "other_message",
                        "body": "other content"
                    }
                ]
            }
        """.trimIndent()

        assertThat(browserConnector.deserializeFindings(findingsMessage))
            .singleElement()
            .satisfiesKt {
                assertThat(it.messageId).isEqualTo("test_displayFindings")
                assertThat(it.body).singleElement()
                    .satisfiesKt { finding ->
                        assertThat(finding.filePath).isEqualTo("/test/file.kt")
                    }
            }
    }

    @Test
    fun `parseFindingsMessages should process valid findings and verify mappedFindings populated`() {
        val mockVirtualFile = mock<VirtualFile> {
            on { isDirectory } doReturn false
            on { path } doReturn "/test/file.kt"
        }
        val mockDocument = mock<Document> {
            on { lineCount } doReturn 5
            on { getLineStartOffset(0) } doReturn 0
            on { getLineEndOffset(0) } doReturn 10
        }

        // The light test project has no content root on disk, so stub its roots and the project check for the mocked file.
        mockkStatic(::isRealPathInsideAny)
        try {
            val roots = listOf(Path.of("/test"))
            every { realContentRootPaths(project) } returns roots
            every { isRealPathInsideAny("/test/file.kt", roots) } returns true

            mockStatic(LocalFileSystem::class.java).use { localFileSystemMock ->
                localFileSystemMock.`when`<LocalFileSystem> { LocalFileSystem.getInstance() }.thenReturn(mockLocalFileSystem)
                whenever(mockLocalFileSystem.findFileByIoFile(any())) doReturn mockVirtualFile

                mockStatic(FileDocumentManager::class.java).use { fileDocumentManagerMock ->
                    fileDocumentManagerMock.`when`<FileDocumentManager> { FileDocumentManager.getInstance() } doReturn mockFileDocumentManager
                    whenever(mockFileDocumentManager.getDocument(mockVirtualFile)) doReturn mockDocument
                    whenever(mockCodeScanManager.isIgnoredIssue(any(), any(), any(), any())) doReturn false

                    val issue = FlareCodeScanIssue(
                        startLine = 1, endLine = 1, comment = "Test comment", title = "Test Issue",
                        description = Description("Test description", "Test text"), detectorId = "test-detector",
                        detectorName = "Test Detector", findingId = "test-finding-id", ruleId = "test-rule",
                        relatedVulnerabilities = listOf("related-id-1"), severity = "HIGH",
                        recommendation = Recommendation("Fix this", "https://example.com"),
                        suggestedFixes = listOf(SuggestedFix("Fix code", "Fixed code")),
                        scanJobId = "test-job-id", language = "kotlin", autoDetected = false,
                        filePath = "/test/file.kt", findingContext = "test context"
                    )

                    val aggregatedIssue = AggregatedCodeScanIssue("/test/file.kt", listOf(issue))
                    val findingsMessage = """
                    {
                        "additionalMessages": [
                            {
                                "messageId": "test_codeReviewFindings",
                                "body": "${jacksonObjectMapper().writeValueAsString(listOf(aggregatedIssue)).replace("\"", "\\\"")}"
                            },
                            {
                                "messageId": "other_message",
                                "body": "other content"
                            }
                        ]
                    }
                    """.trimIndent()

                    browserConnector.parseFindingsMessages(findingsMessage)

                    val issuesCaptor = argumentCaptor<List<CodeWhispererCodeScanIssue>>()
                    verify(mockCodeScanManager).addOnDemandIssues(
                        issuesCaptor.capture(),
                        any(),
                        eq(CodeWhispererConstants.CodeAnalysisScope.AGENTIC)
                    )

                    assertThat(issuesCaptor.firstValue).isNotEmpty()
                    assertThat(issuesCaptor.firstValue[0].title).isEqualTo("Test Issue")
                }
            }
        } finally {
            unmockkStatic(::isRealPathInsideAny)
        }
    }

    @Test
    fun `parseFindingsMessages skips files outside the project content roots and tells the user`() {
        val projectDir = tempFolder.newFolder("project").toPath().toRealPath()

        withContentRoots(listOf(projectDir)) { browserConnector.parseFindingsMessages(findingsMessageForTempFile()) }

        // The file exists and has a document, so only the project check keeps it from being reported.
        verify(mockCodeScanManager, never()).addOnDemandIssues(
            any(),
            any(),
            eq(CodeWhispererConstants.CodeAnalysisScope.AGENTIC)
        )
        // The one dropped entry holds two issues, and both are counted.
        assertThat(notificationListener.notifications.map { it.content }).containsExactly(
            message("codewhisperer.codescan.issues_not_shown_outside_project", 2)
        )
        assertThat(notificationListener.notifications.single().content).contains("2 code issues because their files are")
    }

    @Test
    fun `parseFindingsMessages tells the user when no content root can be resolved`() {
        withContentRoots(emptyList()) { browserConnector.parseFindingsMessages(findingsMessageForTempFile()) }

        verify(mockCodeScanManager, never()).addOnDemandIssues(
            any(),
            any(),
            eq(CodeWhispererConstants.CodeAnalysisScope.AGENTIC)
        )
        // The one dropped entry holds two issues, and both are counted.
        assertThat(notificationListener.notifications.map { it.content }).containsExactly(
            message("codewhisperer.codescan.issues_not_shown_no_content_root", 2)
        )
    }

    private fun withContentRoots(roots: List<Path>, block: () -> Unit) {
        mockkStatic(::realContentRootPaths)
        try {
            every { realContentRootPaths(project) } returns roots
            block()
        } finally {
            unmockkStatic(::realContentRootPaths)
        }
    }

    // A findings message with one entry of two issues on an existing file in tempFolder, which is outside the test project.
    private fun findingsMessageForTempFile(): String {
        val outsideFile = tempFolder.newFile("file.kt").toPath()
        Files.writeString(outsideFile, "class Outside\n")
        val filePath = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(outsideFile)).path

        val issue = FlareCodeScanIssue(
            startLine = 1, endLine = 1, comment = null, title = "Outside Issue",
            description = Description("Test description", "Test text"), detectorId = "test-detector",
            detectorName = "Test Detector", findingId = "test-finding-id", ruleId = null,
            relatedVulnerabilities = emptyList(), severity = "HIGH",
            recommendation = Recommendation("Fix this", "https://example.com"), suggestedFixes = emptyList(),
            scanJobId = "test-job-id", language = "kotlin", autoDetected = false,
            filePath = filePath, findingContext = "test context"
        )

        val aggregatedIssue = AggregatedCodeScanIssue(filePath, listOf(issue, issue.copy(startLine = 2, endLine = 2)))
        return """
        {
            "additionalMessages": [
                {
                    "messageId": "test_codeReviewFindings",
                    "body": "${jacksonObjectMapper().writeValueAsString(listOf(aggregatedIssue)).replace("\"", "\\\"")}"
                }
            ]
        }
        """.trimIndent()
    }

    @Test
    fun `parseFindingsMessages should skip directory files and not populate mappedFindings`() {
        val mockDirectoryFile = mock<VirtualFile> { on { isDirectory } doReturn true }

        mockStatic(LocalFileSystem::class.java).use { localFileSystemMock ->
            localFileSystemMock.`when`<LocalFileSystem> { LocalFileSystem.getInstance() } doReturn mockLocalFileSystem
            whenever(mockLocalFileSystem.findFileByIoFile(any())) doReturn mockDirectoryFile

            val issue = FlareCodeScanIssue(
                startLine = 1, endLine = 1, comment = null, title = "Test Issue",
                description = Description("Test description", "Test text"), detectorId = "test-detector",
                detectorName = "Test Detector", findingId = "test-finding-id", ruleId = null,
                relatedVulnerabilities = emptyList(), severity = "MEDIUM",
                recommendation = Recommendation("Fix this", "https://example.com"), suggestedFixes = emptyList(),
                scanJobId = "test-job-id", language = "kotlin", autoDetected = true,
                filePath = "/test/directory", findingContext = "test context"
            )

            val aggregatedIssue = AggregatedCodeScanIssue("/test/directory", listOf(issue))
            val findingsMessage = """
            {
                "additionalMessages": [
                    {
                        "messageId": "test_displayFindings",
                        "body": "${jacksonObjectMapper().writeValueAsString(listOf(aggregatedIssue)).replace("\"", "\\\"")}"
                    },
                    {
                        "messageId": "other_message",
                        "body": "other content"
                    }
                ]
            }
            """.trimIndent()

            browserConnector.parseFindingsMessages(findingsMessage)

            verify(mockCodeScanManager, never()).addOnDemandIssues(
                any(),
                any(),
                eq(CodeWhispererConstants.CodeAnalysisScope.AGENTIC)
            )
        }
    }

    @Test
    fun `parseFindingsMessages should handle invalid JSON gracefully`() {
        val findingsMessage = """
            {
                "additionalMessages": [
                    {
                        "messageId": "test_codeReviewFindings",
                        "body": "invalid json"
                    },
                    {
                        "body": "invalid json"
                    }
                ]
            }
        """.trimIndent()

        browserConnector.parseFindingsMessages(findingsMessage)

        verify(mockCodeScanManager, never()).addOnDemandIssues(any(), any(), any())
    }

    @Test
    fun `chat page load report goes no further than the log`() = runTest {
        val pageMessageHandler = CompletableDeferred<Function<String, JBCefJSQuery.Response>>()
        val pageMessages = mock<JBCefJSQuery>()
        doAnswer {
            pageMessageHandler.complete(it.getArgument(0))
            null
        }.whenever(pageMessages).addHandler(any())
        val browser = mock<Browser> {
            on { receiveMessageQuery } doReturn pageMessages
        }
        val app = mock<AmazonQApp> {
            on { tabTypes } doReturn listOf(TEST_TAB_TYPE)
        }
        val messagesToApp = MessageConnector()
        val connection = AppConnection(
            app = app,
            messagesFromAppToUi = MessageConnector(),
            messagesFromUiToApp = messagesToApp,
            messageTypeRegistry = MessageTypeRegistry().apply { register(LAST_TEST_MESSAGE, LastTestMessage::class) },
        )
        backgroundScope.launch { BrowserConnector(project = project).connect(browser, listOf(connection)) }
        val sendFromPage = pageMessageHandler.await()

        // Without the tab type these would go to the chat handlers, which do nothing for a command they do not know.
        listOf("chatUiScript", "connectorAdapter", "chatUiNotDefined", "policy", "other").forEach { source ->
            sendFromPage.apply("""{"command":"$CHAT_PAGE_LOAD_REPORT_COMMAND","tabType":"$TEST_TAB_TYPE","params":{"source":"$source"}}""")
        }
        sendFromPage.apply("""{"command":"$CHAT_PAGE_LOAD_REPORT_COMMAND","tabType":"$TEST_TAB_TYPE"}""")
        sendFromPage.apply("""{"command":"$LAST_TEST_MESSAGE","tabType":"$TEST_TAB_TYPE"}""")
        messagesToApp.flow.first { it is LastTestMessage }

        assertThat(messagesToApp.flow.replayCache).containsExactly(LastTestMessage(LAST_TEST_MESSAGE, TEST_TAB_TYPE))
    }

    @Test
    fun `acknowledging deprecation notice persists only the deprecation setting`() {
        val settings = MeetQSettings()

        acknowledgeChatPromptOption(CLIENT_DEPRECATION_NOTICE_ID, settings)

        assertThat(settings.deprecationNoticeAcknowledged).isTrue()
        assertThat(settings.pairProgrammingAcknowledged).isFalse()
    }

    @Test
    fun `old feature card acknowledgement remains supported`() {
        val settings = MeetQSettings()

        acknowledgeChatPromptOption(PROGRAMMER_MODE_CARD_ID, settings)

        assertThat(settings.pairProgrammingAcknowledged).isTrue()
        assertThat(settings.deprecationNoticeAcknowledged).isFalse()
    }

    private data class LastTestMessage(val command: String, val tabType: String) : AmazonQMessage

    private companion object {
        const val TEST_TAB_TYPE = "testTab"
        const val LAST_TEST_MESSAGE = "lastTestMessage"
    }
}
