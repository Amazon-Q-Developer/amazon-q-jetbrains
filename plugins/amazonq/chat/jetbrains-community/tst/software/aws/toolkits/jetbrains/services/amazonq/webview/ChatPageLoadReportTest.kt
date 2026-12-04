// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.webview

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class ChatPageLoadReportTest {
    private val scriptFiles = ChatPageScriptFiles(
        connectorAdapterUrl = "https://assets.test/mynah/js/connectorAdapter.js",
        chatUiUrl = "https://assets.test/amazonq-ui.js",
    )
    private val scriptFilesText =
        "(Chat UI script: https://assets.test/amazonq-ui.js, connector adapter script: https://assets.test/mynah/js/connectorAdapter.js, " +
            "script sources: https://assets.test)"

    @Test
    fun `describes the script files that did not load with their locations and the allowed script sources`() {
        assertThat(describe(report("chatUiScript")))
            .isEqualTo("Amazon Q chat page did not start chat: the Chat UI script did not load $scriptFilesText")
        assertThat(describe(report("connectorAdapter")))
            .isEqualTo("Amazon Q chat page did not start chat: the connector adapter script did not load $scriptFilesText")
        assertThat(describe(report("chatUiNotDefined")))
            .isEqualTo("Amazon Q chat page did not start chat: the Chat UI script loaded without defining the Chat UI $scriptFilesText")
    }

    @Test
    fun `describes a script file that did not load when the script file locations are not known`() {
        assertThat(describeChatPageLoadReport(node(report("chatUiScript")), null))
            .isEqualTo("Amazon Q chat page did not start chat: the Chat UI script did not load")
    }

    @Test
    fun `describes what the page policy did not allow`() {
        assertThat(describe(policyReport("script-src-attr", "inline")))
            .isEqualTo("Amazon Q chat page policy did not allow \"inline\" (script-src-attr)")
    }

    @Test
    fun `script file reports and page policy reports start differently`() {
        val scriptFileReports = listOf("chatUiScript", "connectorAdapter", "chatUiNotDefined").map { describe(report(it)) }
        val policyDescription = describe(policyReport("script-src-elem", "https://example.com/file.js"))

        assertThat(scriptFileReports).allSatisfy { assertThat(it).startsWith("Amazon Q chat page did not start chat: ") }
        assertThat(policyDescription).startsWith("Amazon Q chat page policy did not allow ").doesNotContain("did not start chat")
    }

    @Test
    fun `limits the reported values to 200 characters`() {
        val description = describe(
            policyReport("d".repeat(300), "https://example.com/${"a".repeat(300)}")
        )

        assertThat(description)
            .isEqualTo("Amazon Q chat page policy did not allow \"https://example.com/${"a".repeat(180)}\" (${"d".repeat(200)})")
    }

    @Test
    fun `leaves out the query and fragment of the reported values`() {
        assertThat(describe(policyReport("script-src-elem?name=value", "https://example.com/file.js?name=value#part")))
            .isEqualTo("Amazon Q chat page policy did not allow \"https://example.com/file.js\" (script-src-elem)")
        assertThat(describe(policyReport("script-src-elem#part", "https://example.com/file.js#part?name=value")))
            .isEqualTo("Amazon Q chat page policy did not allow \"https://example.com/file.js\" (script-src-elem)")
        assertThat(describe(policyReport("img-src", "https://example.com/?${"v".repeat(300)}")))
            .isEqualTo("Amazon Q chat page policy did not allow \"https://example.com/\" (img-src)")
    }

    @Test
    fun `keeps printable characters only`() {
        val description = describe(
            policyReport("script-src-elem\nsecond line\ttab", "https://example.com/a\u0000b\u001bc\u007fd\u00e9e\u202ef\r\n")
        )

        assertThat(description)
            .isEqualTo("Amazon Q chat page policy did not allow \"https://example.com/a?b?c?d?e?f??\" (script-src-elem?second line?tab)")
    }

    @Test
    fun `leaves out reported values that are not text`() {
        val notText = listOf("42", "true", "null", """{"text":"script-src"}""", """["script-src"]""")

        assertThat(notText).allSatisfy { value ->
            assertThat(describe("""{"command":"chatPageLoadReport","params":{"source":"policy","directive":$value,"blockedUri":$value}}"""))
                .isEqualTo("Amazon Q chat page policy did not allow \"\" ()")
        }
        assertThat(describe("""{"command":"chatPageLoadReport","params":{"source":"policy"}}"""))
            .isEqualTo("Amazon Q chat page policy did not allow \"\" ()")
    }

    @Test
    fun `does not describe a report with another source`() {
        val otherSources = listOf(
            "\"other\"", "\"CHATUISCRIPT\"", "\"chatUiScript \"", "\"\"", "42", "true", "null", """{"source":"policy"}""", """["policy"]""",
        )

        assertThat(otherSources).allSatisfy { source ->
            assertThat(describe("""{"command":"chatPageLoadReport","params":{"source":$source}}""")).isNull()
        }
        assertThat(describe("""{"command":"chatPageLoadReport"}""")).isNull()
        assertThat(describe("""{"command":"chatPageLoadReport","params":"policy"}""")).isNull()
        assertThat(describe("""{"command":"chatPageLoadReport","params":null}""")).isNull()
        assertThat(describe("""{"command":"chatPageLoadReport","source":"policy"}""")).isNull()
    }

    @Test
    fun `does not describe other messages`() {
        val otherMessages = listOf(
            """{"command":"aws/chat/ready"}""",
            """{"command":"aws/chat/ready","params":{"source":"policy"}}""",
            """{"command":["chatPageLoadReport"],"params":{"source":"policy"}}""",
            """{"params":{"source":"policy"}}""",
            """{}""",
            "\"chatPageLoadReport\"",
            """["chatPageLoadReport"]""",
            "null",
        )

        assertThat(otherMessages).allSatisfy { assertThat(describe(it)).isNull() }
    }

    private fun describe(json: String) = describeChatPageLoadReport(node(json), scriptFiles)

    private fun node(json: String): JsonNode = MAPPER.readTree(json)

    private fun policyReport(directive: String, blockedUri: String) = report("policy", mapOf("directive" to directive, "blockedUri" to blockedUri))

    private fun report(source: String, values: Map<String, String> = emptyMap()) =
        MAPPER.writeValueAsString(mapOf("command" to CHAT_PAGE_LOAD_REPORT_COMMAND, "params" to mapOf("source" to source) + values))

    private companion object {
        val MAPPER = jacksonObjectMapper()
    }
}
