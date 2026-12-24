package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import org.slf4j.LoggerFactory
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.transaction.support.TransactionTemplate

/**
 * Transactions that take tables or give them back.
 *
 * Two hosts who swap the tables of two parties each hold what the other is waiting for, in any
 * order one could choose. PostgreSQL then ends one of the two, and that one is run again, when the
 * other has finished. After a few times the table counts as taken, which by then it is.
 */
class TableTransactions(
    private val transactions: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun <T : Any> execute(work: () -> T): T {
        var last: PessimisticLockingFailureException? = null
        repeat(ATTEMPTS) {
            try {
                return transactions.execute { work() }
            } catch (deadlock: PessimisticLockingFailureException) {
                log.warn("two changes to the same tables waited for each other; starting this one again")
                last = deadlock
            }
        }
        throw DomainError.SlotTaken().apply { initCause(last) }
    }

    private companion object {
        const val ATTEMPTS = 3
    }
}
