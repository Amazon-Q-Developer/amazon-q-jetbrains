// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.webview

import com.intellij.testFramework.ApplicationRule
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import software.amazon.q.jetbrains.core.webview.LocalAssetJBCefRequestHandler
import software.aws.toolkits.jetbrains.settings.MeetQSettings
import java.util.Base64

class BrowserTest {
    @Rule
    @JvmField
    val applicationRule = ApplicationRule()

    @Test
    fun `chat prompt acknowledgements include old and deprecation settings`() {
        val settings = MeetQSettings().apply {
            disclaimerAcknowledged = true
            pairProgrammingAcknowledged = true
            deprecationNoticeAcknowledged = true
        }

        assertThat(chatPromptAcknowledgements(settings)).isEqualTo(
            ChatPromptAcknowledgements(
                disclaimerAcknowledged = true,
                pairProgrammingAcknowledged = true,
                deprecationNoticeAcknowledged = true,
            )
        )
    }

    @Test
    fun `chat page runs scripts from the asset origin and its own inline scripts`() {
        val html = generateHtml()

        assertThat(POLICY.findAll(html).toList()).hasSize(1)
        assertThat(policy(html)).isEqualTo("script-src $ASSET_ORIGIN 'nonce-${scriptNonce(html)}'; object-src 'none'; base-uri 'none'")
    }

    @Test
    fun `chat page policy allows script files from the origins of the script files the page loads`() {
        val otherOrigin = "https://chat-ui.test:8443"
        val html = generateHtml(chatUiUrl = "$otherOrigin/build/amazonq-ui.js?version=1#part")
        val scriptFileUrls = scripts(html).mapNotNull { it.attribute("src") }

        assertThat(scriptFileUrls).containsExactly(CONNECTOR_ADAPTER_URL, "$otherOrigin/build/amazonq-ui.js?version=1#part")
        assertThat(policy(html)).isEqualTo("script-src $ASSET_ORIGIN $otherOrigin 'nonce-${scriptNonce(html)}'; object-src 'none'; base-uri 'none'")
    }

    @Test
    fun `script sources are the plain origins of the script file locations`() {
        assertThat(ChatWebviewPage.scriptFiles(CHAT_UI_SCRIPT_URL).sources).containsExactly(ASSET_ORIGIN)
        assertThat(ChatWebviewPage.scriptFiles("amazonq-ui.js").sources).containsExactly(ASSET_ORIGIN)
        assertThat(ChatWebviewPage.scriptFiles("https://user@chat-ui.test/amazonq-ui.js").sources).containsExactly(ASSET_ORIGIN)
        assertThat(ChatWebviewPage.scriptFiles("https://chat-ui.test; img-src 'none'/amazonq-ui.js").sources).containsExactly(ASSET_ORIGIN)
        assertThat(ChatPageScriptFiles("https://one.test/a.js", "https://two.test").sources).containsExactly("https://one.test", "https://two.test")
    }

    @Test
    fun `chat page declares its script policy before its scripts`() {
        val html = generateHtml()

        assertThat(html.indexOf("http-equiv=\"Content-Security-Policy\"")).isBetween(0, html.indexOf("<script"))
    }

    @Test
    fun `chat page loads the connector adapter and the given Chat UI script as deferred script files`() {
        val html = generateHtml()
        val externalScripts = scripts(html).filter { it.attribute("src") != null }

        assertThat(externalScripts.map { it.attribute("src") }).containsExactly(CONNECTOR_ADAPTER_URL, CHAT_UI_SCRIPT_URL)
        assertThat(externalScripts.map { it.attribute("id") }).containsExactly(CONNECTOR_ADAPTER_SCRIPT_ID, CHAT_UI_SCRIPT_ID)
        assertThat(externalScripts).allSatisfy { script ->
            assertThat(script.attributes).containsPattern("""\sdefer(\s|$)""")
            assertThat(script.attribute("nonce")).isNull()
            assertThat(script.body).isBlank()
        }
    }

    @Test
    fun `every inline script carries the nonce in the page policy`() {
        val html = generateHtml()
        val inlineScripts = scripts(html).filter { it.attribute("src") == null }

        assertThat(inlineScripts).isNotEmpty
        assertThat(inlineScripts).allSatisfy { script ->
            assertThat(script.attribute("nonce")).isNotBlank()
            assertThat(policy(html).substringBefore(";")).endsWith(" 'nonce-${script.attribute("nonce")}'")
        }
    }

    @Test
    fun `nonce is 32 bytes in base64`() {
        val nonce = scriptNonce(generateHtml())

        assertThat(nonce).matches("^[A-Za-z0-9+/]+={0,2}$")
        assertThat(Base64.getDecoder().decode(nonce)).hasSize(32)
    }

    @Test
    fun `each generated page has a new nonce`() {
        val nonces = List(20) { scriptNonce(generateHtml()) }

        assertThat(nonces).doesNotHaveDuplicates()
    }

    @Test
    fun `inline scripts remove their nonce attribute first`() {
        val inlineScripts = scripts(generateHtml()).filter { it.attribute("src") == null }

        assertThat(inlineScripts).isNotEmpty
        assertThat(inlineScripts).allSatisfy { script ->
            assertThat(script.statements.first()).isEqualTo("document.currentScript.removeAttribute(\"nonce\");")
        }
    }

    @Test
    fun `first inline script removes the policy element after its own nonce attribute`() {
        val firstInlineScript = scripts(generateHtml()).first { it.attribute("src") == null }

        assertThat(firstInlineScript.statements.take(2)).containsExactly(
            "document.currentScript.removeAttribute(\"nonce\");",
            "document.querySelector('meta[http-equiv=\"Content-Security-Policy\"]')?.remove();",
        )
    }

    @Test
    fun `chat page has no event handler attributes and no javascript URLs`() {
        val html = generateHtml()
        // The nonce is random text, so keep it out of the attribute scan.
        val markup = scripts(html).mapNotNull { it.attribute("nonce") }.fold(html) { text, nonce -> text.replace(nonce, "nonce-value") }
            .replace(SCRIPT) { "<script${it.groupValues[1]}></script>" }
            .replace(STYLE, "<style></style>")
        val elements = ELEMENT.findAll(markup).toList()

        assertThat(elements.map { it.groupValues[1] }).contains("html", "script", "body")
        assertThat(elements.map { it.value }).allSatisfy { element ->
            assertThat(element).doesNotContainPattern("""(?i)(^|[\s"'/])on[a-z]+\s*=""")
        }
        assertThat(html).doesNotContainPattern("""(?i)javascript\s*:""")
    }

    @Test
    fun `startup script starts chat when the Chat UI script loads or if it has already run once the page is parsed`() {
        val html = generateHtml()
        val scripts = scripts(html)
        val chatUiScript = scripts.single { it.attribute("src") == CHAT_UI_SCRIPT_URL }
        val startupScript = startupScript(html)

        assertThat(chatUiScript.attribute("id")).isEqualTo(CHAT_UI_SCRIPT_ID)
        assertThat(scripts.indexOf(startupScript)).isGreaterThan(scripts.indexOf(chatUiScript))
        assertThat(startupScript.statements.takeLast(7)).containsExactly(
            "if (typeof amazonQChat === \"undefined\") {",
            "chatUiScript.addEventListener(\"load\", init);",
            "} else if (document.readyState === \"loading\") {",
            "document.addEventListener(\"DOMContentLoaded\", init);",
            "} else {",
            "init();",
            "}",
        )
        // init is defined, then handed to one of the two listeners or called, and is not used anywhere else.
        assertThat(Regex("""\binit\b""").findAll(startupScript.body).toList()).hasSize(4)
    }

    @Test
    fun `startup script reports a script file that does not load`() {
        assertThat(startupScript().statements).containsSubsequence(
            "const chatUiScript = document.getElementById(\"$CHAT_UI_SCRIPT_ID\");",
            "chatUiScript.addEventListener(\"error\", () => reportToIde({ source: \"chatUiScript\" }));",
            "document.getElementById(\"$CONNECTOR_ADAPTER_SCRIPT_ID\").addEventListener(\"error\", () => reportToIde({ source: \"connectorAdapter\" }));",
        )
    }

    @Test
    fun `startup script reports a Chat UI script that loads without defining the Chat UI`() {
        val statements = startupScript().statements

        assertThat(statements.drop(statements.indexOf("const init = () => {")).take(5)).containsExactly(
            "const init = () => {",
            "if (typeof amazonQChat === \"undefined\") {",
            "reportToIde({ source: \"chatUiNotDefined\" });",
            "}",
            "const hybridChatConnector = connectorAdapter.initiateAdapter(",
        )
    }

    @Test
    fun `startup script reports what the page policy does not allow up to 10 times`() {
        val statements = startupScript().statements
        val listener = statements.drop(statements.indexOf("document.addEventListener(\"securitypolicyviolation\", event => {")).take(5)

        assertThat(statements).containsOnlyOnce("let policyReportCount = 0;")
        assertThat(statements.indexOf("let policyReportCount = 0;")).isLessThan(statements.indexOf(listener.first()))
        assertThat(listener).containsExactly(
            "document.addEventListener(\"securitypolicyviolation\", event => {",
            "if (policyReportCount++ < 10) {",
            "reportToIde({ source: \"policy\", directive: shorten(event.violatedDirective), blockedUri: shorten(event.blockedURI) });",
            "}",
            "});",
        )
        assertThat(Regex("""\bpolicyReportCount\b""").findAll(startupScript().body).toList()).hasSize(2)
    }

    @Test
    fun `startup script shortens reported values before they leave the page`() {
        val statement = startupScript().statements.single { it.startsWith("const shorten = ") }
        assertThat(statement).matches(SHORTEN.pattern)
        val (separators, limit) = checkNotNull(SHORTEN.matchEntire(statement)).destructured

        // What the expression in the page gives: the text before the first separator, up to the limit.
        fun shortened(value: String) = value.split(Regex(separators))[0].take(limit.toInt())

        assertThat(shortened("https://example.com/${"a".repeat(300)}")).isEqualTo("https://example.com/${"a".repeat(180)}")
        assertThat(shortened("https://example.com/${"a".repeat(300)}?name=value#part")).isEqualTo("https://example.com/${"a".repeat(180)}")
        assertThat(shortened("https://example.com/file.js?name=${"v".repeat(300)}")).isEqualTo("https://example.com/file.js")
        assertThat(shortened("https://example.com/file.js#${"p".repeat(300)}")).isEqualTo("https://example.com/file.js")
        assertThat(shortened("https://example.com/?name=value")).isEqualTo("https://example.com/")
        assertThat(shortened("https://example.com/file.js#part?name=value")).isEqualTo("https://example.com/file.js")
        assertThat(shortened("script-src-attr")).isEqualTo("script-src-attr")
        assertThat(shortened("inline")).isEqualTo("inline")
        assertThat(shortened("")).isEmpty()
    }

    @Test
    fun `startup script sends reports through the IDE bridge and a report that cannot be sent does not stop it`() {
        val statements = startupScript().statements

        assertThat(statements.drop(statements.indexOf("const reportToIde = params => {")).take(7)).containsExactly(
            "const reportToIde = params => {",
            "try {",
            "const message = { command: \"chatPageLoadReport\", params };",
            POST_MESSAGE_TO_IDE,
            "} catch (e) {",
            "}",
            "};",
        )
    }

    @Test
    fun `startup script registers its reports before it defines how chat starts`() {
        val statements = startupScript().statements

        assertThat(statements[2]).isEqualTo("const reportToIde = params => {")
        assertThat(statements).containsSubsequence(
            "const reportToIde = params => {",
            "document.addEventListener(\"securitypolicyviolation\", event => {",
            "chatUiScript.addEventListener(\"error\", () => reportToIde({ source: \"chatUiScript\" }));",
            "document.getElementById(\"$CONNECTOR_ADAPTER_SCRIPT_ID\").addEventListener(\"error\", () => reportToIde({ source: \"connectorAdapter\" }));",
            "const init = () => {",
        )
    }

    @Test
    fun `reports carry the source and for the page policy the directive and the address`() {
        val html = generateHtml()
        val startupScript = startupScript(html)

        assertThat(Regex("""reportToIde\((.*?)\)[;)]""").findAll(startupScript.body).map { it.groupValues[1] }.toList()).containsExactlyInAnyOrder(
            "{ source: \"policy\", directive: shorten(event.violatedDirective), blockedUri: shorten(event.blockedURI) }",
            "{ source: \"chatUiScript\" }",
            "{ source: \"connectorAdapter\" }",
            "{ source: \"chatUiNotDefined\" }",
        )
        assertThat(Regex("""\bevent\.\w+""").findAll(startupScript.body).map { it.value }.toList())
            .containsExactly("event.violatedDirective", "event.blockedURI")
        assertThat(scripts(html).map { it.body }).noneMatch { it.contains(scriptNonce(html)) }
    }

    private fun generateHtml(chatUiUrl: String = CHAT_UI_SCRIPT_URL) = ChatWebviewPage.getWebviewHTML(
        isCodeTransformAvailable = true,
        isCodeScanAvailable = true,
        highlightCommand = null,
        activeProfile = null,
        postMessageToJavaJsCode = POST_MESSAGE_TO_IDE,
        scriptFiles = ChatWebviewPage.scriptFiles(chatUiUrl),
    )

    private fun startupScript(html: String = generateHtml()) = scripts(html).single { it.body.contains("amazonQChat.createChat(") }

    private fun policy(html: String) = POLICY.findAll(html).single().groupValues[1]

    private fun scriptNonce(html: String) = scripts(html).mapNotNull { it.attribute("nonce") }.distinct().single()

    private fun scripts(html: String) = SCRIPT.findAll(html).map { Script(it.groupValues[1], it.groupValues[2]) }.toList()

    private data class Script(val attributes: String, val body: String) {
        val statements = body.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("//") }

        fun attribute(name: String) = Regex("""(?i)(?:^|\s)${Regex.escape(name)}="([^"]*)"""").find(attributes)?.groupValues?.get(1)
    }

    private companion object {
        const val ASSET_ORIGIN = "${LocalAssetJBCefRequestHandler.PROTOCOL}://${LocalAssetJBCefRequestHandler.AUTHORITY}"
        const val CONNECTOR_ADAPTER_URL = "$ASSET_ORIGIN/mynah/js/connectorAdapter.js"
        const val CHAT_UI_SCRIPT_URL = "$ASSET_ORIGIN/amazonq-ui.js"
        const val CHAT_UI_SCRIPT_ID = "amazonq-chat-ui-script"
        const val CONNECTOR_ADAPTER_SCRIPT_ID = "amazonq-connector-adapter-script"
        const val POST_MESSAGE_TO_IDE = "window.postMessageToIde(JSON.stringify(message));"

        // Attributes of a start tag. A quoted value can contain ">".
        const val ATTRIBUTES = """(?:"[^"]*"|'[^']*'|[^>"'])*"""

        val POLICY = Regex("""(?i)<meta http-equiv="Content-Security-Policy" content="([^"]*)">""")
        val SCRIPT = Regex("""(?is)<script\b($ATTRIBUTES)>(.*?)</script>""")
        val STYLE = Regex("""(?is)<style\b$ATTRIBUTES>.*?</style>""")
        val ELEMENT = Regex("""(?i)<([a-z][a-z0-9]*)\b$ATTRIBUTES>""")

        // The statement in the page that shortens a reported value: the separators it cuts at, and the length limit.
        val SHORTEN = Regex("""const shorten = value => String\(value\)\.split\(/(\[[^\]/]+])/\)\[0]\.slice\(0, (\d+)\);""")
    }
}
