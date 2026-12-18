// Copyright 2022 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.codescan.listeners

import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.isFile
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.CodeWhispererCodeScanIssue
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.CodeWhispererCodeScanManager
import software.aws.toolkits.jetbrains.services.codewhisperer.explorer.CodeWhispererExplorerActionManager
import software.aws.toolkits.jetbrains.services.codewhisperer.explorer.isUserBuilderId
import software.aws.toolkits.jetbrains.services.codewhisperer.util.CodeWhispererConstants

internal class CodeWhispererCodeScanDocumentListener(val project: Project) : DocumentListener {

    override fun documentChanged(event: DocumentEvent) {
        val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
        val scanManager = CodeWhispererCodeScanManager.getInstance(project)
        // A document with no scan nodes, such as the terminal's output, has no findings to update.
        if (scanManager.hasScanNodes(file)) {
            updateFindings(scanManager, file, event)
        }

        val activeEditor = FileEditorManager.getInstance(project).selectedEditor
        if (activeEditor != null && activeEditor.file == file &&
            file.isFile && CodeWhispererExplorerActionManager.getInstance().isAutoEnabledForCodeScan() &&
            !CodeWhispererExplorerActionManager.getInstance().isMonthlyQuotaForCodeScansExceeded() &&
            !isUserBuilderId(project)
        ) {
            scanManager.createDebouncedRunCodeScan(CodeWhispererConstants.CodeAnalysisScope.FILE)
        }
    }

    // Changes the findings in the scan nodes through the scan manager, which touches the results view only on the EDT,
    // because this listener runs on the thread that delivers the event. As before, the range highlighter of a finding
    // that the edit invalidates is cleared and disposed here, on that thread.
    private fun updateFindings(scanManager: CodeWhispererCodeScanManager, file: VirtualFile, event: DocumentEvent) {
        val deletedLineCount = event.oldFragment.toString().count { it == '\n' }
        val insertedLineCount = event.newFragment.toString().count { it == '\n' }

        val lineOffset = when {
            deletedLineCount == 0 && insertedLineCount != 0 -> insertedLineCount
            deletedLineCount != 0 && insertedLineCount == 0 -> -deletedLineCount
            else -> 0
        }

        val editedTextRange = TextRange(event.offset, event.offset + event.oldLength)
        scanManager.updateScanNodesForOffSet(event.document, lineOffset, editedTextRange)
        val nodes = scanManager.getOverlappingScanNodes(file, editedTextRange)
        nodes.forEach {
            val issue = it.userObject as CodeWhispererCodeScanIssue
            scanManager.updateScanNode(it, issue.copy(isInvalid = true))
            issue.rangeHighlighter?.textAttributes = null
            issue.rangeHighlighter?.dispose()
            scanManager.removeIssue(issue)
        }
        scanManager.updateScanNodes(file)
    }
}
