package io.music_assistant.client.api

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** One connection attempt did not finish its handshake within the bound. */
internal class ConnectAttemptTimeoutException(timeoutMs: Long) :
    Exception("Connect attempt timed out after ${timeoutMs}ms")

/**
 * Bounds one connection attempt's handshake, not the session that follows it.
 *
 * [session] must call `onEstablished` when the upgrade completed; it normally
 * stays suspended for the lifetime of the connection. A session that established
 * is never cut by [timeoutMs]: [run] then waits until the session ends, exactly
 * like the underlying transport call. A handshake that has not established in
 * time is cancelled and fails with [ConnectAttemptTimeoutException], so a hung
 * handshake cannot hold the reconnect ladder for the engine's full request
 * timeout (60 s on Darwin).
 *
 * A session that fails before establishing propagates that failure at once, with
 * no timeout wait: a DNS or connection-refused error must stay immediate.
 */
internal class ConnectAttempt(private val timeoutMs: Long) {
    private sealed interface Outcome {
        data object Finished : Outcome
        data class Failed(val cause: Throwable) : Outcome
    }

    private sealed interface First {
        data object Established : First
        data class Ended(val outcome: Outcome) : First
    }

    suspend fun run(session: suspend (onEstablished: () -> Unit) -> Unit): Unit = coroutineScope {
        val established = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Outcome>()
        val sessionJob = launch {
            val outcome = try {
                session { established.complete(Unit) }
                Outcome.Finished
            } catch (t: Throwable) {
                // Captured, not rethrown: a CancellationException from the session
                // (the Darwin engine ends a dead socket with one) is a connection
                // failure to the caller, and a failure must not escape the child.
                Outcome.Failed(t)
            }
            ended.complete(outcome)
        }

        val first = withTimeoutOrNull(timeoutMs) {
            select<First> {
                established.onAwait { First.Established }
                ended.onAwait { First.Ended(it) }
            }
        } ?: run {
            sessionJob.cancelAndJoin()
            throw ConnectAttemptTimeoutException(timeoutMs)
        }

        when (first) {
            First.Established -> when (val outcome = ended.await()) {
                Outcome.Finished -> Unit
                is Outcome.Failed -> throw outcome.cause
            }

            is First.Ended -> when (val outcome = first.outcome) {
                Outcome.Finished -> error("Session ended before the handshake completed")
                is Outcome.Failed -> throw outcome.cause
            }
        }
    }
}
