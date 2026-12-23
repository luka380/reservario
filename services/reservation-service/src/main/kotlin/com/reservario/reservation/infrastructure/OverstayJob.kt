package com.reservario.reservation.infrastructure

import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.application.WalkInTables
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** Every minute, holds on to the tables of parties who are staying longer than planned. */
@Component
class OverstayJob(
    private val walkIns: WalkInTables,
    private val availability: AvailabilityService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${reservario.overstay.interval-ms:60000}")
    fun run() {
        try {
            walkIns.extendOverstays().forEach { availability.forgetPeriod(it.restaurantId, it.from, it.to) }
        } catch (e: DataAccessException) {
            log.error("could not extend overstaying parties; trying again in a minute", e)
        }
    }
}
