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
     * Every payload the timeline can be handed.
     *
     * An event of a type that is not here is stored without its payload, for good. New messages in
     * these files are covered by themselves, and `TimelineRegistryTest` compares the list with the
     * contracts.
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
