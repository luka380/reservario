package com.reservario.reservation.api

import com.reservario.reservation.application.AvailabilityService
import org.springframework.boot.actuate.endpoint.annotation.Endpoint
import org.springframework.boot.actuate.endpoint.annotation.Selector
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation
import org.springframework.stereotype.Component
import java.util.UUID

/** For whoever runs the service: works out every bookable day of a restaurant again. See docs/OPERATIONS.md. */
@Component
@Endpoint(id = "availability")
class AvailabilityEndpoint(
    private val availability: AvailabilityService,
) {
    @WriteOperation
    fun rebuild(
        @Selector restaurantId: UUID,
    ): Map<String, Int> = mapOf("days" to availability.rebuildAll(restaurantId))
}
