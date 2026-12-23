package com.reservario.reservation.infrastructure

import com.reservario.reservation.application.BookingLookup
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** Guessing at codes that do not exist leaves rows behind; they are worthless once the window is over. */
@Component
class LookupAttemptPurgeJob(
    private val lookup: BookingLookup,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${reservario.lookup.purge-interval-ms:3600000}")
    fun run() {
        try {
            lookup.forgetOldAttempts()
        } catch (e: DataAccessException) {
            log.error("could not purge old lookup attempts; trying again in an hour", e)
        }
    }
}
