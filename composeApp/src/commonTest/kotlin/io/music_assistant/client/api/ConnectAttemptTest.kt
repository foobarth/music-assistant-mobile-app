package io.music_assistant.client.api

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ConnectAttemptTest {
    @Test
    fun `a handshake that never completes times out`() = runTest {
        assertFailsWith<ConnectAttemptTimeoutException> {
            ConnectAttempt(timeoutMs = 100).run { awaitCancellation() }
        }
    }

    @Test
    fun `an established session is not cut by the handshake timeout`() = runTest {
        val session = launch {
            ConnectAttempt(timeoutMs = 100).run { onEstablished ->
                onEstablished()
                awaitCancellation()
            }
        }
        advanceTimeBy(10_000)
        runCurrent()

        assertTrue(session.isActive)
        session.cancel()
    }

    @Test
    fun `a failure before establishing propagates immediately`() = runTest {
        assertFailsWith<IllegalStateException> {
            ConnectAttempt(timeoutMs = 100).run { error("handshake failed") }
        }
    }

    @Test
    fun `a failure after establishing propagates`() = runTest {
        assertFailsWith<IllegalStateException> {
            ConnectAttempt(timeoutMs = 100).run { onEstablished ->
                onEstablished()
                error("connection dropped")
            }
        }
    }
}
