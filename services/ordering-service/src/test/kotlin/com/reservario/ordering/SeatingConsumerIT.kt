package com.reservario.ordering

import com.google.protobuf.Message
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.reservation.v1.Reservation
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.contracts.reservation.v1.TablesReassigned
import com.reservario.ordering.application.NewLine
import com.reservario.ordering.infrastructure.SeatingConsumer
import com.reservario.ordering.infrastructure.Session
import com.reservario.platform.events.EventReader
import com.reservario.platform.messaging.IdempotentConsumer
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** The till following what the host does with a booking. */
@Tag("integration")
class SeatingConsumerIT {
    private val till = Till("seating_consumer_it")
    private val consumer = SeatingConsumer(till.orders, EventReader(IdempotentConsumer(till.jdbc), till.transactions), till.bills)
    private val booking = UUID.randomUUID()
    private val t1 = UUID.randomUUID()
    private val t2 = UUID.randomUUID()

    @BeforeEach
    fun seed() = till.reset()

    private fun uuid(value: UUID) = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private fun event(
        type: String,
        payload: Message,
    ): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(uuid(UUID.randomUUID()))
            .setEventType(type)
            .setPayload(ProtoAny.pack(payload))
            .build()

    private fun reservation(change: String) =
        event(
            "reservation.$change",
            ReservationChanged
                .newBuilder()
                .setRestaurantId(uuid(till.menu.restaurantId))
                .setReservation(
                    Reservation
                        .newBuilder()
                        .setId(uuid(booking))
                        .setPartySize(4)
                        .addTableUnitIds(uuid(t1))
                        .addTableLabels("T1"),
                ).build(),
        )

    private fun reassigned() =
        event(
            "tables.merged",
            TablesReassigned
                .newBuilder()
                .setRestaurantId(uuid(till.menu.restaurantId))
                .setReservationId(uuid(booking))
                .addAllNewTableUnitIds(listOf(uuid(t1), uuid(t2)))
                .addAllNewLabels(listOf("T1", "T2"))
                .build(),
        )

    private fun session(): Session? = till.sessions.findByReservation(till.menu.restaurantId, booking)

    @Test
    fun `seating a booking opens its bill, once`() {
        val seated = reservation("seated")

        consumer.handle(seated)
        consumer.handle(seated)
        consumer.handle(reservation("seated"))

        assertEquals(1, till.sessions.openSessions(till.menu.restaurantId).size)
        assertEquals(listOf("T1"), session()?.tables?.map { it.label })
    }

    @Test
    fun `the bill goes where the booking is moved`() {
        consumer.handle(reservation("seated"))
        val moved = reassigned()

        consumer.handle(moved)
        consumer.handle(moved)

        assertEquals(setOf("T1", "T2"), session()?.tables?.map { it.label }?.toSet())
        assertEquals(1, till.published().count { it == "session.moved" })
    }

    @Test
    fun `a booking moved before anybody sat down has no bill to move`() {
        consumer.handle(reassigned())

        assertNull(session())
    }

    @Test
    fun `finishing a booking closes a bill nobody owes anything on, and leaves one they do`() {
        consumer.handle(reservation("seated"))
        val waiter = till.token("SERVER")
        val id = checkNotNull(session()).id
        till.orders.addLines(waiter, id, listOf(NewLine(till.menu.item("Pljeskavica"), BigDecimal.ONE)))

        consumer.handle(reservation("completed"))
        assertEquals("OPEN", session()?.status, "somebody still has to pay")

        val bill = till.bills.billsFor(waiter, id).single()
        till.bills.takePayment(waiter, bill.id, "CARD", bill.totals.total, null, null)
        consumer.handle(reservation("completed"))
        assertEquals("CLOSED", session()?.status)
    }
}
