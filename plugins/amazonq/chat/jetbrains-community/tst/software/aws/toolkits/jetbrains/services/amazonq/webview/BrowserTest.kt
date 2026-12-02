// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.aws.toolkits.jetbrains.services.amazonq.webview

import com.intellij.testFramework.ApplicationRule
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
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
        assertThat(policy(html)).isEqualTo("script-src $ASSET_ORIGIN 'nonce-${scriptNonce(html)}'")
    }

    @Test
    fun `chat page declares its script policy before its scripts`() {
        val html = generateHtml()

        assertThat(html.indexOf("http-equiv=\"Content-Security-Policy\"")).isBetween(0, html.indexOf("<script"))
    }

    @Test
    fun `chat page loads the connector adapter and the given Chat UI script as deferred script files`() {
        val html = generateHtml()
        val scriptOrigin = policy(html).removePrefix("script-src ").substringBefore(" ")
        val externalScripts = scripts(html).filter { it.attribute("src") != null }

        assertThat(externalScripts.map { it.attribute("src") }).containsExactly(
            "$scriptOrigin/mynah/js/connectorAdapter.js",
            CHAT_UI_SCRIPT_URL,
        )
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
            assertThat(policy(html)).endsWith(" 'nonce-${script.attribute("nonce")}'")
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
    fun `startup script starts chat when the Chat UI script loads`() {
        val scripts = scripts(generateHtml())
        val chatUiScript = scripts.single { it.attribute("src") == CHAT_UI_SCRIPT_URL }
        val startupScript = scripts.single { it.body.contains("amazonQChat.createChat(") }

        assertThat(chatUiScript.attribute("id")).isEqualTo(CHAT_UI_SCRIPT_ID)
        assertThat(scripts.indexOf(startupScript)).isGreaterThan(scripts.indexOf(chatUiScript))
        assertThat(startupScript.body.indexOf("document.getElementById(\"$CHAT_UI_SCRIPT_ID\").addEventListener(\"load\", init);"))
            .isGreaterThan(startupScript.body.indexOf("const init = () => {"))
        // init is defined and handed to the listener, and is not called anywhere else.
        assertThat(Regex("""\binit\b""").findAll(startupScript.body).toList()).hasSize(2)
    }

    private fun generateHtml() = ChatWebviewPage.getWebviewHTML(
        isCodeTransformAvailable = true,
        isCodeScanAvailable = true,
        highlightCommand = null,
        activeProfile = null,
        postMessageToJavaJsCode = "window.postMessageToIde(JSON.stringify(message));",
        mynahResource = CHAT_UI_SCRIPT_URL,
    )

    private fun policy(html: String) = POLICY.findAll(html).single().groupValues[1]

    private fun scriptNonce(html: String) = scripts(html).mapNotNull { it.attribute("nonce") }.distinct().single()

    private fun scripts(html: String) = SCRIPT.findAll(html).map { Script(it.groupValues[1], it.groupValues[2]) }.toList()

    private data class Script(val attributes: String, val body: String) {
        val statements = body.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("//") }

        fun attribute(name: String) = Regex("""(?i)(?:^|\s)${Regex.escape(name)}="([^"]*)"""").find(attributes)?.groupValues?.get(1)
    }

    private companion object {
        const val ASSET_ORIGIN = "https://toolkitasset"
        const val CHAT_UI_SCRIPT_URL = "$ASSET_ORIGIN/amazonq-ui.js"
        const val CHAT_UI_SCRIPT_ID = "amazonq-chat-ui-script"

        // Attributes of a start tag. A quoted value can contain ">".
        const val ATTRIBUTES = """(?:"[^"]*"|'[^']*'|[^>"'])*"""

        val POLICY = Regex("""(?i)<meta http-equiv="Content-Security-Policy" content="([^"]*)">""")
        val SCRIPT = Regex("""(?is)<script\b($ATTRIBUTES)>(.*?)</script>""")
        val STYLE = Regex("""(?is)<style\b$ATTRIBUTES>.*?</style>""")
        val ELEMENT = Regex("""(?i)<([a-z][a-z0-9]*)\b$ATTRIBUTES>""")
    }
}
