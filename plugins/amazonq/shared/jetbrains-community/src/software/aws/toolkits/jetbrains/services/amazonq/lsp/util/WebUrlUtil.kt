// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.lsp.util

import java.net.URI
import java.net.URISyntaxException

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
