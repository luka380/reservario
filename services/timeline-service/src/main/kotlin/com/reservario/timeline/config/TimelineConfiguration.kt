package com.reservario.timeline.config

import com.google.protobuf.TypeRegistry
import com.google.protobuf.util.JsonFormat
import com.reservario.contracts.identity.v1.IdentityEvents
import com.reservario.contracts.ordering.v1.OrderingEvents
import com.reservario.contracts.reservation.v1.ReservationEvents
import com.reservario.contracts.restaurant.v1.RestaurantEvents
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder

@Configuration
class TimelineConfiguration {
    @Bean
    fun objectMapper(): ObjectMapper = jacksonMapperBuilder().build()

    /**
     * Teaches JsonFormat every payload type the timeline may be handed.
     *
     * A type missing from here *is* effectively fatal, whatever the earlier comment here
     * claimed. The entry is still written, but with the type url in place of the payload —
     * and in an append-only store that is not a gap in the rendering, it is the data gone.
     * Every ordering event was stored that way for a while: recorded, and empty.
     *
     * Registered by file rather than by message, so a new event type in an existing
     * `*_events.proto` is covered the moment it is added. `TimelineRegistryTest` asserts the
     * coverage against the contracts, because a list maintained by hand is a list that
     * drifts.
     */
    @Bean
    fun protobufPrinter(): JsonFormat.Printer =
        JsonFormat
            .printer()
            .usingTypeRegistry(
                TypeRegistry
                    .newBuilder()
                    .add(IdentityEvents.getDescriptor().messageTypes)
                    .add(RestaurantEvents.getDescriptor().messageTypes)
                    .add(ReservationEvents.getDescriptor().messageTypes)
                    .add(OrderingEvents.getDescriptor().messageTypes)
                    .build(),
            ).omittingInsignificantWhitespace()
}
