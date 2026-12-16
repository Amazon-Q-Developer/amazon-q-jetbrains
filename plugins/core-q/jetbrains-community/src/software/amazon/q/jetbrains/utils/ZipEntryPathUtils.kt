// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.amazon.q.jetbrains.utils

import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths

// Longest prefix of a zip entry name that resolveZipEntryUnderRoot puts in an exception message.
private const val MAX_REPORTED_ENTRY_NAME_LENGTH = 100

/**
 * Returns [entryName] joined onto the absolute path of [destDir] and normalized. A leading '/', which is how a walked
 * top-level zip file system entry stringifies, stays under [destDir].
 *
 * @throws IllegalArgumentException when [entryName] joined onto [destDir] is not a valid path on this platform (a
 * drive-letter name such as `C:/x` is valid on its own on Windows and invalid after the join), or when the result is
 * [destDir] itself or not under it. The message carries the first 100 characters of [entryName] without ISO control
 * characters, U+2028 and U+2029.
 */
fun resolveZipEntryUnderRoot(destDir: Path, entryName: String): Path {
    val root = destDir.toAbsolutePath().normalize()
    val reportedName = entryName.take(MAX_REPORTED_ENTRY_NAME_LENGTH).filter { !it.isISOControl() && it != '\u2028' && it != '\u2029' }
    val destPath = try {
        Paths.get(root.toString(), entryName).normalize()
    } catch (_: InvalidPathException) {
        // The InvalidPathException message repeats the raw name, so it is not attached as the cause.
        throw IllegalArgumentException("Zip entry '$reportedName' is not a valid path")
    }
    require(destPath != root && destPath.startsWith(root)) { "Zip entry '$reportedName' resolves outside the extraction directory" }
    return destPath
}
