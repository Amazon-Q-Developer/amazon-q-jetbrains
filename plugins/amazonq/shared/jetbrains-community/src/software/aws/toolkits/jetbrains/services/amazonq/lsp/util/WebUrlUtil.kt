// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.lsp.util

import com.intellij.ide.BrowserUtil
import org.slf4j.LoggerFactory
import software.amazon.q.core.utils.debug
import java.net.URI
import java.net.URISyntaxException

private val LOG = LoggerFactory.getLogger("WebUrlUtil")

/**
 * Returns true only when [url] parses as an absolute `http` or `https` URI (any case) with a non-blank host.
 */
fun isWebUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = try {
        URI(url)
    } catch (_: URISyntaxException) {
        return false
    }
    val isHttpScheme = uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)
    return isHttpScheme && !uri.host.isNullOrBlank()
}

/**
 * Opens [url] in the browser and returns true when [isWebUrl] accepts it.
 * Otherwise opens nothing, logs only the URI scheme (or null) at debug level, and returns false.
 */
fun browseIfWebUrl(url: String?): Boolean {
    if (url != null && isWebUrl(url)) {
        BrowserUtil.browse(url)
        return true
    }
    LOG.debug { "Not opening link with scheme: ${url?.let(::schemeOrNull)}" }
    return false
}

private fun schemeOrNull(url: String): String? = try {
    URI(url).scheme
} catch (_: URISyntaxException) {
    null
}
