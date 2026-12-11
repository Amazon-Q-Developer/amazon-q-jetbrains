// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.gradle

import org.gradle.api.GradleException
import java.io.File
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest

private const val SHA384_PREFIX = "sha384:"

/**
 * Throws [GradleException] if [hashes] has no `sha384:` entry, or if the first one differs from the SHA-384 of [file].
 * Both checks ignore case. When the hash differs, it also tries to delete [file].
 */
fun verifySha384(file: File, hashes: List<String>) {
    val actual = SHA384_PREFIX + sha384Hex(file)
    val expected = hashes.firstOrNull { it.startsWith(SHA384_PREFIX, ignoreCase = true) }
        ?: throw GradleException("No sha384 hash for ${file.name}: expected a $SHA384_PREFIX entry in $hashes, actual $actual")

    if (!expected.equals(actual, ignoreCase = true)) {
        val deleted = if (file.delete()) "Deleted" else "Could not delete"
        throw GradleException("Hash mismatch for ${file.name}: expected $expected, actual $actual. $deleted ${file.path}")
    }
}

private fun sha384Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-384")
    DigestInputStream(file.inputStream(), digest).use { it.copyTo(OutputStream.nullOutputStream()) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
