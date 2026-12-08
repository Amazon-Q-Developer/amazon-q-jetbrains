// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.lsp.util

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource

class WebUrlUtilTest {
    @ParameterizedTest
    @ValueSource(
        strings = [
            "http://example.com",
            "https://example.com/docs",
            "HTTP://EXAMPLE.COM",
            "Https://example.com/docs",
            "https://example.com/search?q=amazon+q&page=2#results",
            "https://example.com:8443/docs",
        ]
    )
    fun `isWebUrl accepts http and https urls that have a host`(url: String) {
        assertThat(isWebUrl(url)).isTrue()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "file:///etc/hosts",
            "file://localhost/etc/hosts",
            "jar:file:/tmp/app.jar!/index.html",
            "javascript:void(0)",
            "mailto:someone@example.com",
            "myapp://open?item=1",
            "ftp://example.com/file.txt",
        ]
    )
    fun `isWebUrl rejects other schemes`(url: String) {
        assertThat(isWebUrl(url)).isFalse()
    }

    @ParameterizedTest
    @ValueSource(strings = ["/docs/page.html", "docs/page.html", "//example.com/docs", "example.com"])
    fun `isWebUrl rejects relative references`(url: String) {
        assertThat(isWebUrl(url)).isFalse()
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = ["   ", "\t\n"])
    fun `isWebUrl rejects null and blank input`(url: String?) {
        assertThat(isWebUrl(url)).isFalse()
    }

    @ParameterizedTest
    @ValueSource(strings = ["https://exa mple.com", "https://[::1", "http://example.com/%zz", "https:", "http://", "://example.com"])
    fun `isWebUrl rejects malformed input`(url: String) {
        assertThat(isWebUrl(url)).isFalse()
    }

    @ParameterizedTest
    @ValueSource(strings = ["https:///x", "https://:443/docs", "https:docs"])
    fun `isWebUrl rejects http and https urls without a host`(url: String) {
        assertThat(isWebUrl(url)).isFalse()
    }
}
