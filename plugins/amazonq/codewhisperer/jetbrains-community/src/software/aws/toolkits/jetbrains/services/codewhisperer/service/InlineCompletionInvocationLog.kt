// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.service

import com.intellij.openapi.application.ApplicationInfo
import org.slf4j.Logger
import software.amazon.q.core.utils.debug
import software.amazon.q.core.utils.info
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.textDocument.InlineCompletionItem
import software.aws.toolkits.jetbrains.services.amazonq.lsp.model.aws.textDocument.InlineCompletionListWithReferences
import software.aws.toolkits.jetbrains.services.codewhisperer.model.CaretPosition
import software.aws.toolkits.jetbrains.services.codewhisperer.model.FileContextInfo

/**
 * Logs invocation metadata at INFO, and the current line's left context and the recommendation text at DEBUG.
 */
internal fun Logger.logInlineCompletionInvocation(
    sessionId: String,
    fileContextInfo: FileContextInfo,
    caretPosition: CaretPosition,
    completion: InlineCompletionListWithReferences?,
    latency: Double?,
    exceptionType: String?,
) {
    val items = completion?.items.orEmpty()
    info { inlineCompletionInfoMessage(sessionId, fileContextInfo.filename, caretPosition, latency, exceptionType, items.size) }
    debug { inlineCompletionDebugMessage(sessionId, fileContextInfo.caretContext.leftContextOnCurrentLine, items) }
}

private fun inlineCompletionInfoMessage(
    sessionId: String,
    filename: String,
    caretPosition: CaretPosition,
    latency: Double?,
    exceptionType: String?,
    recommendationCount: Int,
): String =
    "SessionId: $sessionId, " +
        "Jetbrains IDE: ${ApplicationInfo.getInstance().fullApplicationName}, " +
        "IDE version: ${ApplicationInfo.getInstance().apiVersion}, " +
        "Filename: $filename, " +
        "Cursor line: ${caretPosition.line}, " +
        "Caret offset: ${caretPosition.offset}, " +
        latency?.let { "Latency: $it, " }.orEmpty() +
        exceptionType?.let { "Exception Type: $it, " }.orEmpty() +
        "Recommendation count: $recommendationCount"

private fun inlineCompletionDebugMessage(
    sessionId: String,
    leftContextOnCurrentLine: String,
    items: List<InlineCompletionItem>,
): String {
    val recommendations = items.map { it.insertText.trimEnd() }
        .reduceIndexedOrNull { index, acc, recommendation -> "$acc\n[${index + 1}]\n$recommendation" }
    return "SessionId: $sessionId, " +
        "Left context of current line: $leftContextOnCurrentLine, " +
        "Recommendations: \n${recommendations ?: "None"}"
}
