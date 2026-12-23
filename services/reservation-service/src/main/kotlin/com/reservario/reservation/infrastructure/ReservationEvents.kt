package com.reservario.reservation.infrastructure

import com.reservario.platform.events.DomainEvents
import com.reservario.platform.messaging.OutboxRepository
import org.springframework.stereotype.Component
import java.time.Clock

/** What happens to bookings and to the tables they take. */
@Component
class ReservationEvents(
    outbox: OutboxRepository,
    clock: Clock,
) : DomainEvents(outbox, clock, topic = "reservario.reservation.events.v1", aggregateType = "reservation")
