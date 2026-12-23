package com.reservario.restaurant.infrastructure

import com.reservario.platform.events.DomainEvents
import com.reservario.platform.messaging.OutboxRepository
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * What changes at a restaurant.
 *
 * reservation-service builds its read-only replica of tables, units, combinations and
 * business days from these, so an event that is not emitted is a table nobody can book.
 */
@Component
class RestaurantEvents(
    outbox: OutboxRepository,
    clock: Clock,
) : DomainEvents(outbox, clock, topic = "reservario.restaurant.events.v1", aggregateType = "restaurant")
