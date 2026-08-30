package com.reservario.restaurant.application

import com.reservario.restaurant.infrastructure.RestaurantRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Keeps every restaurant's horizon materialised.
 *
 * Runs shortly after midnight and again on start-up, because a service that was down
 * overnight would otherwise leave a hole at the far end of the booking horizon. The work is
 * idempotent, so running it twice costs nothing and running it late costs only lateness.
 */
@Component
class MaterializationJob(
    private val restaurants: RestaurantRepository,
    private val schedule: ScheduleAppService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @EventListener(ApplicationReadyEvent::class)
    fun onStartup() = runForAll("startup")

    @Scheduled(cron = "0 5 0 * * *")
    fun nightly() = runForAll("nightly")

    private fun runForAll(trigger: String) {
        val active = restaurants.search(query = null, city = null, limit = MAX_RESTAURANTS)
        if (active.isEmpty()) return
        log.info("materialising schedules for {} restaurant(s), trigger={}", active.size, trigger)
        active.forEach { restaurant ->
            runCatching { schedule.materialize(restaurant.id) }
                .onFailure { log.error("materialisation failed for {}", restaurant.slug, it) }
        }
    }

    private companion object {
        const val MAX_RESTAURANTS = 500
    }
}
