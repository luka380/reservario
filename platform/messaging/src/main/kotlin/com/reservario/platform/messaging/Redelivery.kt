package com.reservario.platform.messaging

import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.TransientDataAccessException
import org.springframework.kafka.listener.DefaultErrorHandler
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.util.backoff.BackOff
import org.springframework.util.backoff.ExponentialBackOff
import org.springframework.util.backoff.FixedBackOff
import java.io.IOException

private const val FIRST_WAIT_MS = 1_000L
private const val LONGEST_WAIT_MS = 30_000L
private const val TRIES = 5L

/**
 * What to do with an event whose handler failed.
 *
 * While the database is away nothing else would succeed either, so the consumer waits for it
 * however long it takes. Any other failure is most likely about this one event, and after a
 * few tries it is logged and passed over, or it would hold up everything behind it for good.
 */
internal fun redelivery(): DefaultErrorHandler = DefaultErrorHandler().apply { setBackOffFunction { _, failure -> backOffFor(failure) } }

internal fun backOffFor(failure: Throwable): BackOff =
    if (isOutage(failure)) {
        ExponentialBackOff().apply {
            initialInterval = FIRST_WAIT_MS
            maxInterval = LONGEST_WAIT_MS
        }
    } else {
        FixedBackOff(FIRST_WAIT_MS, TRIES)
    }

private fun isOutage(failure: Throwable): Boolean =
    generateSequence(failure) { it.cause }.any {
        it is DataAccessResourceFailureException ||
            it is TransientDataAccessException ||
            it is CannotCreateTransactionException ||
            it is IOException
    }
