// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.amazon.q.jetbrains.utils

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.project.Project
import org.slf4j.LoggerFactory
import software.amazon.q.core.utils.warn
import software.amazon.q.resources.AwsCoreBundle
import java.net.URI
import java.net.URISyntaxException

private val LOG = LoggerFactory.getLogger("software.amazon.q.jetbrains.utils.WebUrlUtils")

/**
 * Returns true only when [url] parses as an absolute `http` or `https` URI (any case) with a host name and with no
 * user information in its authority, so `https://name@example.com/docs` is refused. The host name does not need to be
 * one that [URI] can read, so `https://build_server/docs` is accepted. `mailto:` and every other scheme are not web
 * URLs, on purpose.
 */
fun isWebUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = try {
        URI(url)
    } catch (_: URISyntaxException) {
        return false
    }
    val isHttpScheme = uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)
    return isHttpScheme && !hasUserInfo(uri) && hasHostName(uri)
}

// A browser reads the part of an authority before its last '@' as user information, also where URI does not.
private fun hasUserInfo(uri: URI): Boolean = uri.rawAuthority.orEmpty().contains('@')

// URI leaves the host null for an authority such as "build_server", which is not a valid host name, so in that case
// the host name is read from the authority without its port.
private fun hasHostName(uri: URI): Boolean =
    !uri.host.isNullOrBlank() || uri.rawAuthority.orEmpty().substringBefore(':').isNotBlank()

/**
 * Opens [url] in the browser and returns true when [isWebUrl] accepts it. Otherwise opens nothing and returns false.
 * A null or blank [url] (nothing to open) is not logged. Any other refused [url] is logged in one WARN line with only
 * its URI scheme (`none` when it has none or does not parse), and when [project] is not null it also shows one warning
 * notification without the URL.
 */
fun browseIfWebUrl(url: String?, project: Project? = null): Boolean {
    if (url.isNullOrBlank()) return false
    if (isWebUrl(url)) {
        BrowserUtil.browse(url)
        return true
    }
    LOG.warn { "Did not open a link that is not a web URL, URI scheme: ${uriSchemeOrNull(url) ?: "none"}" }
    if (project != null) {
        notifyWarn(
            title = AwsCoreBundle.message("aws.notification.title.amazonq"),
            content = AwsCoreBundle.message("general.link_not_opened"),
            project = project,
        )
    }
    return false
}

/** Returns the scheme of [url] read as a [URI], or null when it has no scheme or does not parse. */
fun uriSchemeOrNull(url: String): String? = try {
    URI(url).scheme
} catch (_: URISyntaxException) {
    null
}
