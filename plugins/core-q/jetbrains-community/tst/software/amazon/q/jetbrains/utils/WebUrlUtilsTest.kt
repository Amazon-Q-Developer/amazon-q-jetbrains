// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.amazon.q.jetbrains.utils

import com.intellij.ide.BrowserUtil
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

class WebUrlUtilsTest {
    private val openedLinks = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        mockkStatic(BrowserUtil::class)
        every { BrowserUtil.browse(any<String>()) } answers { openedLinks += firstArg<String>() }
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(BrowserUtil::class)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "http://example.com",
            "https://example.com/docs",
            "HTTP://EXAMPLE.COM",
            "Https://example.com/docs",
            "https://example.com/search?q=amazon+q&page=2#results",
            "https://example.com:8443/docs",
            "https://example.com/users/@me",
            "https://example.com/share?to=someone@example.com",
        ]
    )
    fun `isWebUrl accepts http and https urls that have a host`(url: String) {
        assertThat(isWebUrl(url)).isTrue()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "https://build_server/docs",
            "http://build_server:8080/docs",
            "https://my_host.example.com/x",
        ]
    )
    fun `isWebUrl accepts http and https urls whose host name is not one that URI can read`(url: String) {
        assertThat(isWebUrl(url)).isTrue()
    }

    @ParameterizedTest
    @ValueSource(strings = ["https://:443/docs", "http://:8080/x"])
    fun `isWebUrl rejects http and https urls whose authority has no host name`(url: String) {
        assertThat(isWebUrl(url)).isFalse()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "https://docs.example.com@other.example/signin",
            "https://user@example.com/docs",
            "http://user:secret@example.com/",
            "https://@example.com/docs",
            "https://user@build_server/docs",
            "https://@/x",
            "https://user@:8080/x",
            "http://user:secret@/x",
        ]
    )
    fun `isWebUrl rejects http and https urls whose authority has user information`(url: String) {
        assertThat(isWebUrl(url)).isFalse()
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
    @ValueSource(strings = ["https:///x", "https:///docs", "https:docs", "http:/docs"])
    fun `isWebUrl rejects http and https urls without an authority`(url: String) {
        assertThat(isWebUrl(url)).isFalse()
    }

    @Test
    fun `browseIfWebUrl opens an https link, returns true and logs nothing`() {
        val warnings = warningsLoggedDuring {
            assertThat(browseIfWebUrl("https://example.com/docs?page=1#intro")).isTrue()
        }

        assertThat(openedLinks).containsExactly("https://example.com/docs?page=1#intro")
        assertThat(warnings).isEmpty()
    }

    @Test
    fun `browseIfWebUrl opens a link whose authority is not a host that URI can read`() {
        assertThat(browseIfWebUrl("https://build_server/docs")).isTrue()
        assertThat(openedLinks).containsExactly("https://build_server/docs")
    }

    @ParameterizedTest
    @CsvSource(
        "file:///etc/private-notes.txt, file",
        "mailto:private@example.com, mailto",
        "myapp://open?item=private-item, myapp",
        "https:///private-page, https",
        "https://docs.example.com@other.example/private-page, https",
        "docs/private-page.html, none",
        "https://exa mple.com/private-page, none",
    )
    fun `browseIfWebUrl opens nothing and logs one warn line with only the scheme of a refused link`(url: String, scheme: String) {
        val warnings = warningsLoggedDuring {
            assertThat(browseIfWebUrl(url)).isFalse()
        }

        assertThat(openedLinks).isEmpty()
        assertThat(warnings).containsExactly("Did not open a link that is not a web URL, URI scheme: $scheme")
        assertThat(warnings.single()).doesNotContain("private")
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "   "])
    fun `browseIfWebUrl opens and logs nothing for a blank link`(url: String) {
        val warnings = warningsLoggedDuring {
            assertThat(browseIfWebUrl(url)).isFalse()
        }

        assertThat(openedLinks).isEmpty()
        assertThat(warnings).isEmpty()
    }

    @Test
    fun `browseIfWebUrl opens and logs nothing for a null link`() {
        val warnings = warningsLoggedDuring {
            assertThat(browseIfWebUrl(null)).isFalse()
        }

        assertThat(openedLinks).isEmpty()
        assertThat(warnings).isEmpty()
    }

    @ParameterizedTest
    @CsvSource("file:///etc/hosts, file", "HTTPS://example.com, HTTPS", "mailto:someone@example.com, mailto")
    fun `uriSchemeOrNull returns the scheme of a uri`(url: String, scheme: String) {
        assertThat(uriSchemeOrNull(url)).isEqualTo(scheme)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "docs/page.html", "//example.com/docs", "https://exa mple.com", "://example.com"])
    fun `uriSchemeOrNull returns null for a uri without a scheme and for input that does not parse`(url: String) {
        assertThat(uriSchemeOrNull(url)).isNull()
    }

    // Tests run with the JUL provider of SLF4J, so the WARN lines of WebUrlUtils reach this JUL logger.
    private fun warningsLoggedDuring(block: () -> Unit): List<String> {
        val records = CopyOnWriteArrayList<LogRecord>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                records += record
            }

            override fun flush() {}

            override fun close() {}
        }
        val logger = Logger.getLogger(WEB_URL_UTILS_LOGGER)
        logger.addHandler(handler)
        try {
            block()
        } finally {
            logger.removeHandler(handler)
        }
        return records.filter { it.level == Level.WARNING }.map { it.message }
    }

    private companion object {
        const val WEB_URL_UTILS_LOGGER = "software.amazon.q.jetbrains.utils.WebUrlUtils"
    }
}
