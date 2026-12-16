// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("LazyLog")

package software.aws.toolkits.jetbrains.services.codewhisperer.service

import com.intellij.openapi.application.ApplicationInfo
import com.intellij.testFramework.ApplicationRule
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.slf4j.Logger
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.textDocument.InlineCompletionItem
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.textDocument.InlineCompletionListWithReferences
import software.aws.toolkits.jetbrains.services.codewhisperer.language.languages.CodeWhispererJava
import software.aws.toolkits.jetbrains.services.codewhisperer.model.CaretContext
import software.aws.toolkits.jetbrains.services.codewhisperer.model.CaretPosition
import software.aws.toolkits.jetbrains.services.codewhisperer.model.FileContextInfo

class InlineCompletionInvocationLogTest {
    @Rule
    @JvmField
    val application = ApplicationRule()

    @Test
    fun `info line has the metadata and recommendation count but no editor or recommendation text`() {
        val log = loggerWithDebugEnabled(true)

        log.logInlineCompletionInvocation(SESSION_ID, fileContextInfo, caretPosition, completionOf(FIRST, SECOND), 42.0, null)

        val info = infoMessage(log)
        val appInfo = ApplicationInfo.getInstance()
        assertThat(info).contains(
            "SessionId: $SESSION_ID",
            "Jetbrains IDE: ${appInfo.fullApplicationName}",
            "IDE version: ${appInfo.apiVersion}",
            "Filename: $FILE_NAME",
            "Cursor line: 7",
            "Caret offset: 123",
            "Latency: 42.0",
            "Recommendation count: 2",
        )
        assertThat(info).doesNotContain(LEFT_CONTEXT, FIRST, SECOND, "Exception Type")
    }

    @Test
    fun `debug line has the left context and every recommendation text`() {
        val log = loggerWithDebugEnabled(true)

        log.logInlineCompletionInvocation(SESSION_ID, fileContextInfo, caretPosition, completionOf(FIRST, SECOND), 42.0, null)

        assertThat(debugMessage(log)).contains("SessionId: $SESSION_ID", "Left context of current line: $LEFT_CONTEXT", FIRST, SECOND)
    }

    @Test
    fun `failed invocation logs the exception type and zero recommendations at info`() {
        val log = loggerWithDebugEnabled(true)

        log.logInlineCompletionInvocation(SESSION_ID, fileContextInfo, caretPosition, null, null, "IllegalStateException")

        val info = infoMessage(log)
        assertThat(info).contains("Exception Type: IllegalStateException", "Recommendation count: 0")
        assertThat(info).doesNotContain(LEFT_CONTEXT, "Latency")
        assertThat(debugMessage(log)).contains(LEFT_CONTEXT, "Recommendations: \nNone")
    }

    @Test
    fun `empty recommendation list logs zero recommendations`() {
        val log = loggerWithDebugEnabled(true)

        log.logInlineCompletionInvocation(SESSION_ID, fileContextInfo, caretPosition, completionOf(), 42.0, null)

        assertThat(infoMessage(log)).contains("Recommendation count: 0").doesNotContain(LEFT_CONTEXT)
        assertThat(debugMessage(log)).contains(LEFT_CONTEXT, "Recommendations: \nNone")
    }

    @Test
    fun `nothing is logged at debug when debug is disabled`() {
        val log = loggerWithDebugEnabled(false)

        log.logInlineCompletionInvocation(SESSION_ID, fileContextInfo, caretPosition, completionOf(FIRST), 42.0, null)

        assertThat(infoMessage(log)).contains("Recommendation count: 1").doesNotContain(LEFT_CONTEXT, FIRST)
        verify(log, never()).debug(any<String>(), anyOrNull<Throwable>())
    }

    private fun loggerWithDebugEnabled(enabled: Boolean) = mock<Logger> {
        on { isInfoEnabled } doReturn true
        on { isDebugEnabled } doReturn enabled
    }

    private fun infoMessage(log: Logger): String {
        val captor = argumentCaptor<String>()
        verify(log).info(captor.capture(), anyOrNull<Throwable>())
        return captor.firstValue
    }

    private fun debugMessage(log: Logger): String {
        val captor = argumentCaptor<String>()
        verify(log).debug(captor.capture(), anyOrNull<Throwable>())
        return captor.firstValue
    }

    private fun completionOf(vararg texts: String) = InlineCompletionListWithReferences(
        items = texts.mapIndexed { index, text -> InlineCompletionItem(itemId = "item-$index", insertText = text) },
        sessionId = SESSION_ID,
    )

    private companion object {
        const val SESSION_ID = "test-session-id"
        const val FILE_NAME = "Main.java"
        const val LEFT_CONTEXT = "System.out.prin"
        const val FIRST = "tln(\"first recommendation\")"
        const val SECOND = "tln(\"second recommendation\")"

        val caretPosition = CaretPosition(offset = 123, line = 7)
        val fileContextInfo = FileContextInfo(
            CaretContext(leftFileContext = "class Main {", rightFileContext = "}", leftContextOnCurrentLine = LEFT_CONTEXT),
            FILE_NAME,
            CodeWhispererJava.INSTANCE,
            FILE_NAME,
            null,
        )
    }
}
