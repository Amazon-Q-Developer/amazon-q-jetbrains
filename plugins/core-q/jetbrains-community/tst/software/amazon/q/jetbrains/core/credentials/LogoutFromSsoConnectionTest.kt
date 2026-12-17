// Copyright 2026 Amazon.com, Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

package software.amazon.q.jetbrains.core.credentials

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import software.amazon.awssdk.services.sso.SsoClient
import software.amazon.awssdk.services.sso.model.LogoutRequest
import software.amazon.awssdk.services.ssooidc.SsoOidcClient
import software.amazon.q.core.utils.test.aString
import software.amazon.q.jetbrains.core.MockClientManagerRule
import software.amazon.q.jetbrains.core.credentials.sono.IDENTITY_CENTER_ROLE_ACCESS_SCOPE
import software.amazon.q.jetbrains.core.credentials.sono.Q_SCOPES
import software.amazon.q.jetbrains.core.credentials.sso.AccessToken
import software.amazon.q.jetbrains.core.credentials.sso.DeviceAuthorizationGrantToken
import software.amazon.q.jetbrains.core.credentials.sso.bearer.InteractiveBearerTokenProvider
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

class LogoutFromSsoConnectionTest {
    private val authManagerRule = MockToolkitAuthManagerRule()
    private val clientManagerRule = MockClientManagerRule()

    @JvmField
    @Rule
    val ruleChain = RuleChain(authManagerRule, clientManagerRule)

    private val token = DeviceAuthorizationGrantToken(
        startUrl = aString(),
        region = "eu-west-1",
        accessToken = aString(),
        expiresAt = Instant.now().plus(1, ChronoUnit.HOURS),
    )

    private val directExecutor = Executor { it.run() }

    @Before
    fun setUp() {
        clientManagerRule.create<SsoOidcClient>()
    }

    @Test
    fun `sign-out calls SsoClient logout with the access token off the EDT and closes the client`() {
        val ssoClient = clientManagerRule.create<SsoClient>()
        val logoutCall = CompletableFuture<Pair<LogoutRequest, Boolean>>()
        whenever(ssoClient.logout(any<LogoutRequest>())).thenAnswer {
            logoutCall.complete(it.getArgument<LogoutRequest>(0) to ApplicationManager.getApplication().isDispatchThread)
            null
        }
        var callbackCount = 0

        withConnection(tokenSupplier = { token }) { connection ->
            runInEdtAndWait { logoutFromSsoConnection(null, connection) { callbackCount++ } }

            val (request, ranOnEdt) = logoutCall.get(5, TimeUnit.SECONDS)
            assertThat(request.accessToken()).isEqualTo(token.accessToken)
            assertThat(ranOnEdt).isFalse()
            verify(ssoClient, timeout(5000)).close()
            verify(ssoClient).logout(any<LogoutRequest>())
            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out with sendPortalLogout false skips the portal logout and still completes`() {
        var callbackCount = 0

        withConnection(tokenSupplier = { token }) { connection ->
            val infoLines = infoLinesLoggedDuring {
                runInEdtAndWait { logoutFromSsoConnection(null, connection, sendPortalLogout = false) { callbackCount++ } }
            }

            // With a provider that supports logout and holds a token, only a sign-out that requests no portal logout logs this line.
            assertThat(infoLines).containsExactly("Skipped SSO portal logout: not requested for this sign-out")
            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out with a token calls logout once with the token and the connection region`() {
        val logoutCalls = mutableListOf<Pair<String, String>>()
        var callbackCount = 0

        withConnection(tokenSupplier = { token }) { connection ->
            logoutFromSsoConnectionWith(connection, { callbackCount++ }, { accessToken, region -> logoutCalls.add(accessToken to region) }, directExecutor)

            assertThat(logoutCalls).containsExactly(token.accessToken to "us-east-1")
            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out deletes the connection and invokes the callback when logout throws`() {
        var callbackCount = 0

        withConnection(tokenSupplier = { token }) { connection ->
            logoutFromSsoConnectionWith(connection, { callbackCount++ }, { _, _ -> throw IllegalStateException("logout failed") }, directExecutor)

            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out with no portal logout requested does not submit it and still completes`() {
        val submittedTasks = mutableListOf<Runnable>()
        var callbackCount = 0

        withConnection(tokenSupplier = { token }) { connection ->
            val infoLines = infoLinesLoggedDuring {
                logoutFromSsoConnectionWith(connection, { callbackCount++ }, null) { submittedTasks.add(it) }
            }

            assertThat(submittedTasks).isEmpty()
            assertThat(infoLines).containsExactly("Skipped SSO portal logout: not requested for this sign-out")
            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out without a token does not call logout and still completes`() {
        val logoutCalls = mutableListOf<Pair<String, String>>()
        var callbackCount = 0

        withConnection(tokenSupplier = { null }) { connection ->
            val infoLines = infoLinesLoggedDuring {
                logoutFromSsoConnectionWith(
                    connection,
                    { callbackCount++ },
                    { accessToken, region -> logoutCalls.add(accessToken to region) },
                    directExecutor
                )
            }

            assertThat(logoutCalls).isEmpty()
            assertThat(infoLines).containsExactly("Skipped SSO portal logout: no access token is held")
            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out with a token logs no skipped portal logout`() {
        withConnection(tokenSupplier = { token }) { connection ->
            val infoLines = infoLinesLoggedDuring {
                logoutFromSsoConnectionWith(connection, {}, { _, _ -> }, directExecutor)
            }

            assertThat(infoLines).noneMatch { it.startsWith("Skipped SSO portal logout") }
        }
    }

    @Test
    fun `sign-out does not call logout and still completes when the token cannot be read`() {
        val logoutCalls = mutableListOf<Pair<String, String>>()
        var callbackCount = 0

        withConnection(tokenSupplier = { throw IllegalStateException("token cache unreadable") }) { connection ->
            logoutFromSsoConnectionWith(connection, { callbackCount++ }, { accessToken, region -> logoutCalls.add(accessToken to region) }, directExecutor)

            assertThat(logoutCalls).isEmpty()
            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out deletes the connection, invokes the callback and rethrows a ProcessCanceledException from the token read`() {
        assertCancellationFromTokenReadPropagates(ProcessCanceledException())
    }

    @Test
    fun `sign-out deletes the connection, invokes the callback and rethrows a CancellationException from the token read`() {
        assertCancellationFromTokenReadPropagates(CancellationException("token read cancelled"))
    }

    @Test
    fun `sign-out still completes when the executor rejects the logout task`() {
        var callbackCount = 0

        withConnection(tokenSupplier = { token }) { connection ->
            logoutFromSsoConnectionWith(connection, { callbackCount++ }, { _, _ -> }, { throw RejectedExecutionException() })

            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out does not call logout when the token provider does not support logout`() {
        val logoutCalls = mutableListOf<Pair<String, String>>()
        var callbackCount = 0

        withConnection(tokenSupplier = { token }, supportsLogout = false) { connection ->
            val infoLines = infoLinesLoggedDuring {
                logoutFromSsoConnectionWith(
                    connection,
                    { callbackCount++ },
                    { accessToken, region -> logoutCalls.add(accessToken to region) },
                    directExecutor
                )
            }

            assertThat(logoutCalls).isEmpty()
            assertThat(infoLines).containsExactly("Skipped SSO portal logout: the token provider does not support logout")
            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out of a connection whose scopes do not include sso account access does not call logout and still completes`() {
        val logoutCalls = mutableListOf<Pair<String, String>>()
        var callbackCount = 0

        withConnection(tokenSupplier = { token }, scopes = Q_SCOPES) { connection ->
            val infoLines = infoLinesLoggedDuring {
                logoutFromSsoConnectionWith(
                    connection,
                    { callbackCount++ },
                    { accessToken, region -> logoutCalls.add(accessToken to region) },
                    directExecutor
                )
            }

            assertThat(logoutCalls).isEmpty()
            assertThat(infoLines).containsExactly("Skipped SSO portal logout: the connection scopes do not include sso:account:access")
            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out of a connection whose scopes do not include sso account access never reaches SsoClient logout`() {
        val ssoClient = clientManagerRule.create<SsoClient>()
        var callbackCount = 0

        withConnection(tokenSupplier = { token }, scopes = Q_SCOPES) { connection ->
            runInEdtAndWait { logoutFromSsoConnection(null, connection) { callbackCount++ } }

            verify(ssoClient, never()).logout(any<LogoutRequest>())
            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
        }
    }

    @Test
    fun `sign-out of a connection whose scopes include sso account access with other scopes calls logout once`() {
        val logoutCalls = mutableListOf<Pair<String, String>>()

        withConnection(tokenSupplier = { token }, scopes = Q_SCOPES + IDENTITY_CENTER_ROLE_ACCESS_SCOPE) { connection ->
            val infoLines = infoLinesLoggedDuring {
                logoutFromSsoConnectionWith(connection, {}, { accessToken, region -> logoutCalls.add(accessToken to region) }, directExecutor)
            }

            assertThat(logoutCalls).containsExactly(token.accessToken to "us-east-1")
            assertThat(infoLines).noneMatch { it.startsWith("Skipped SSO portal logout") }
            assertConnectionDeleted(connection)
        }
    }

    // Test JVMs route SLF4J to java.util.logging, so the INFO lines of ToolkitAuthManager's logger are read there.
    private fun infoLinesLoggedDuring(block: () -> Unit): List<String> {
        val records = CopyOnWriteArrayList<LogRecord>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                records += record
            }

            override fun flush() {}

            override fun close() {}
        }
        val logger = Logger.getLogger(ToolkitAuthManager::class.java.name)
        val previousLevel = logger.level
        logger.level = Level.INFO
        logger.addHandler(handler)
        try {
            block()
        } finally {
            logger.removeHandler(handler)
            logger.level = previousLevel
        }
        return records.filter { it.level == Level.INFO }.map { it.message }
    }

    private fun assertCancellationFromTokenReadPropagates(cancellation: RuntimeException) {
        val submittedTasks = mutableListOf<Runnable>()
        var callbackCount = 0

        withConnection(tokenSupplier = { throw cancellation }) { connection ->
            assertThatThrownBy {
                logoutFromSsoConnectionWith(connection, { callbackCount++ }, { _, _ -> }, { submittedTasks.add(it) })
            }.isSameAs(cancellation)

            assertConnectionDeleted(connection)
            assertThat(callbackCount).isEqualTo(1)
            assertThat(submittedTasks).isEmpty()
        }
    }

    private fun assertConnectionDeleted(connection: AwsBearerTokenConnection) {
        assertThat(ToolkitAuthManager.getInstance().getConnection(connection.id)).isNull()
    }

    // Like the real provider, the mocked provider returns no token once the connection is deleted.
    private fun withConnection(
        tokenSupplier: () -> AccessToken?,
        supportsLogout: Boolean = true,
        scopes: List<String> = listOf(IDENTITY_CENTER_ROLE_ACCESS_SCOPE),
        block: (AwsBearerTokenConnection) -> Unit,
    ) {
        mockConstruction(InteractiveBearerTokenProvider::class.java) { provider, _ ->
            var disposed = false
            doAnswer { disposed = true }.whenever(provider).dispose()
            whenever(provider.supportsLogout()).thenReturn(supportsLogout)
            whenever(provider.currentToken()).thenAnswer { if (disposed) null else tokenSupplier() }
        }.use {
            val connection = authManagerRule.createConnection(ManagedSsoProfile("us-east-1", aString(), scopes))
            block(connection as AwsBearerTokenConnection)
        }
    }
}
