package com.reservario.platform.core.outage

import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

/**
 * Leaves a store alone for a moment after it has failed to answer.
 *
 * Redis and MongoDB make things faster and nothing depends on them, but one that hangs would cost
 * every request its whole timeout, several times over. This way one request pays for it, and the
 * rest go straight to what is done without the store.
 */
class Breaker(
    private val pause: Duration = A_MOMENT,
    private val nanos: () -> Long = System::nanoTime,
) {
    private val closedAgainAt = AtomicLong(nanos())

    /** Whether the store failed a moment ago and is not to be asked yet. */
    val isOpen: Boolean get() = nanos() - closedAgainAt.get() < 0

    fun trip() = closedAgainAt.set(nanos() + pause.toNanos())

    /** What [question] answers, or [otherwise] when the store cannot be asked. */
    inline fun <T> ask(
        otherwise: T,
        onFailure: (Exception) -> Unit,
        question: () -> T,
    ): T {
        if (isOpen) return otherwise
        return try {
            question()
        } catch (e: Exception) {
            trip()
            onFailure(e)
            otherwise
        }
    }

    private companion object {
        val A_MOMENT: Duration = Duration.ofSeconds(5)
    }
}
