// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.codewhisperer.codescan.utils

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import software.amazon.q.core.utils.warn
import software.amazon.q.jetbrains.utils.notifyWarn
import software.aws.toolkits.jetbrains.services.codewhisperer.codescan.CodeWhispererCodeScanIssue
import software.aws.toolkits.jetbrains.services.codewhisperer.util.isWithin
import software.aws.toolkits.resources.message
import java.nio.file.Path

private val LOG = LoggerFactory.getLogger("software.aws.toolkits.jetbrains.services.codewhisperer.codescan.utils.CodeScanProjectPathUtils")

/**
 * Drops [filePath] up to and including the first occurrence of [projectName] (or keeps all of it when it has none),
 * joins the rest onto the absolute path of [projectRootPath] and normalizes it. Returns that path when it is strictly
 * inside [projectRootPath], otherwise null. Throws [java.nio.file.InvalidPathException] when [projectRootPath] or the
 * joined path is not a valid path on this platform. Symlinks are not resolved here; [isRealPathInsideAny] checks real paths.
 */
internal fun resolveScanFindingFile(projectRootPath: String, projectName: String, filePath: String): Path? {
    val root = Path.of(projectRootPath).toAbsolutePath().normalize()
    val resolved = Path.of(root.toString(), filePath.substringAfter(projectName)).toAbsolutePath().normalize()
    return if (resolved != root && resolved.startsWith(root)) resolved else null
}

/**
 * Real paths of [project]'s content roots. One read action reads the roots, and each root's real path is resolved
 * after that read action. A root whose real path cannot be resolved is left out and logged in one WARN line with its
 * path and the exception type.
 */
fun realContentRootPaths(project: Project): List<Path> {
    val contentRoots = runReadAction { ProjectRootManager.getInstance(project).contentRoots }
    return contentRoots.mapNotNull { root ->
        try {
            Path.of(root.path).toRealPath()
        } catch (e: Exception) {
            LOG.warn { "Could not resolve the real path of content root ${root.path}: ${e::class.simpleName}" }
            null
        }
    }
}

/**
 * True when the real path of [candidatePath] (symlinks and "." / ".." resolved) is strictly inside one of [realRoots],
 * which are expected to be real paths already, as [realContentRootPaths] returns them. A path that does not exist or
 * cannot be resolved returns false.
 */
fun isRealPathInsideAny(candidatePath: String, realRoots: List<Path>): Boolean {
    val candidate = try {
        Path.of(candidatePath).toRealPath()
    } catch (_: Exception) {
        return false
    }
    return realRoots.any { root -> candidate != root && candidate.startsWith(root) }
}

/**
 * True when the real path of [file] (symlinks and "." / ".." resolved) is strictly inside the real path of one of
 * [project]'s content roots. Real paths are compared, so the result does not depend on whether the project or the
 * file is reached through a symlinked folder. Used through [isIssueFileAllowed] for applySuggestedFix,
 * ignoreSingleIssue and the code-fix zip.
 */
fun isIssueFileInsideProject(project: Project, file: VirtualFile): Boolean =
    isRealPathInsideAny(file.path, realContentRootPaths(project))

/**
 * Checks issue files against [realRoots] with [isRealPathInsideAny], once per file path, and counts the code review
 * issues that are not shown because their file is outside the project.
 */
class OutsideProjectIssueCounter(private val realRoots: List<Path>) {
    private val isInsideByPath = mutableMapOf<String, Boolean>()

    /** Issues counted by [isInsideRoots] and [add]. */
    var count: Int = 0
        private set

    /**
     * Returns [isRealPathInsideAny] for [file], computed on the first call for its path and reused after that.
     * When that is false, adds [issueCount] to [count] on every call.
     */
    fun isInsideRoots(file: VirtualFile, issueCount: Int = 1): Boolean =
        isInsideByPath.getOrPut(file.path) { isRealPathInsideAny(file.path, realRoots) }.also { isInside ->
            if (!isInside) {
                count += issueCount
            }
        }

    /** Adds [issueCount] to [count], for issues dropped before their file is checked. */
    fun add(issueCount: Int = 1) {
        count += issueCount
    }

    /**
     * Logs [count] in one WARN line when it is above zero. The line has no path or file name. It names the unresolved
     * content roots as the reason when [realRoots] is empty, and files outside the project otherwise. When [project] is
     * not null, it also shows one warning notification with [count] and the same reason.
     */
    fun warnIfAny(log: Logger, project: Project? = null) {
        if (count <= 0) return
        val notificationText = if (realRoots.isEmpty()) {
            log.warn { "Code review issues not shown because no content root of the project could be resolved: $count" }
            message("codewhisperer.codescan.issues_not_shown_no_content_root", count)
        } else {
            log.warn { "Code review issues not shown because their file is outside the project: $count" }
            message("codewhisperer.codescan.issues_not_shown_outside_project", count)
        }
        if (project != null) {
            notifyWarn(message("codewhisperer.codescan.scan_display"), notificationText, project)
        }
    }
}

/**
 * True when [file] is under none of [project]'s content roots, comparing paths as they appear without resolving
 * symlinks. A link inside a content root is therefore never outside the project here, even when it points outside it,
 * so [isRealPathInsideAny] still decides for that link.
 */
internal fun isOutsideContentRoots(project: Project, file: VirtualFile): Boolean =
    runReadAction { ProjectRootManager.getInstance(project).contentRoots }.none { file.isWithin(it) }

/**
 * True when a code-scan action may read or change [issue]'s file: the file is inside [project] (see
 * [isIssueFileInsideProject]), or it is the file the user chose for a file review outside the project
 * ([CodeWhispererCodeScanIssue.isReviewedFileOutsideProject]). Used by applySuggestedFix, ignoreSingleIssue and the
 * code-fix zip.
 */
internal fun isIssueFileAllowed(project: Project, issue: CodeWhispererCodeScanIssue): Boolean =
    issue.isReviewedFileOutsideProject || isIssueFileInsideProject(project, issue.file)
