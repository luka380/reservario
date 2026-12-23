package com.reservario.platform.core.sql

import com.reservario.platform.core.error.DomainError
import java.sql.SQLException

/**
 * Turns a named database constraint into a domain error a person can act on.
 *
 * Matching is on the standard JDBC SQLState plus the constraint name in the message, so no
 * driver type appears in application code and the same helper works against any database
 * that reports SQLState correctly.
 */
object ConstraintViolations {
    /** 23P01: exclusion_violation. 23505: unique_violation. */
    private val INTEGRITY_STATES = setOf("23P01", "23505", "23514")

    fun <T> translating(
        constraint: String,
        message: String,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (
            // Whatever wrapped it: only the constraint underneath decides.
            @Suppress("TooGenericExceptionCaught") e: RuntimeException,
        ) {
            if (violates(e, constraint)) throw DomainError.Conflict(message) else throw e
        }

    fun violates(
        failure: Throwable,
        constraint: String,
    ): Boolean =
        generateSequence(failure) { it.cause }
            .filterIsInstance<SQLException>()
            .any { it.sqlState in INTEGRITY_STATES && it.message.orEmpty().contains(constraint) }
}
