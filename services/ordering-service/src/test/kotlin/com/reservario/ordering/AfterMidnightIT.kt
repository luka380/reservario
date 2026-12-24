package com.reservario.ordering

import com.google.protobuf.Message
import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.BusinessDate
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.BusinessDay
import com.reservario.contracts.restaurant.v1.BusinessDayMaterialized
import com.reservario.contracts.restaurant.v1.BusinessDayOverridden
import com.reservario.contracts.restaurant.v1.BusinessDayWindow
import com.reservario.ordering.application.NewLine
import com.reservario.ordering.domain.Money
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.BusinessDayConsumer
import com.reservario.platform.events.EventReader
import com.reservario.platform.messaging.IdempotentConsumer
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** Money taken once the date has changed, on the evening it was earned. */
@Tag("integration")
class AfterMidnightIT {
    private val clock = MovableClock(Instant.EPOCH)
    private val till = Till("after_midnight_it", clock)
    private val days = BusinessDayConsumer(till.houses, EventReader(IdempotentConsumer(till.jdbc), till.transactions))
    private val saturday = LocalDate.of(2027, 10, 30)

    // Saturday, 22:00 in summer time. The clocks go back that night.
    private val evening = Instant.parse("2027-10-30T20:00:00Z")

    private val waiter get() = till.token("SERVER")
    private val manager get() = till.token("MANAGER")
    private val restaurant get() = till.menu.restaurantId

    @BeforeEach
    fun seed() {
        clock.now = evening
        till.reset()
        till.jdbc.sql("UPDATE menu_item_price SET valid_from = '2026-01-01T00:00:00Z'").update()
        days.handle(materialized(day(saturday, evening, Instant.parse("2027-10-30T21:30:00Z"))))
    }

    private fun uuid(value: UUID) = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private fun stamp(at: Instant) = Timestamp.newBuilder().setSeconds(at.epochSecond).build()

    private fun day(
        date: LocalDate,
        opens: Instant,
        closes: Instant,
        status: String = "OPEN",
    ) = BusinessDay
        .newBuilder()
        .setDate(
            BusinessDate
                .newBuilder()
                .setYear(date.year)
                .setMonth(date.monthValue)
                .setDay(date.dayOfMonth),
        ).setStatus(status)
        .addWindows(BusinessDayWindow.newBuilder().setOpensAt(stamp(opens)).setClosesAt(stamp(closes)))
        .build()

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

    private fun materialized(day: BusinessDay) =
        event(
            "businessday.materialized",
            BusinessDayMaterialized
                .newBuilder()
                .setRestaurantId(uuid(restaurant))
                .setDay(day)
                .build(),
        )

    private fun edited(day: BusinessDay) =
        event(
            "businessday.today.edited",
            BusinessDayOverridden
                .newBuilder()
                .setRestaurantId(uuid(restaurant))
                .setDay(day)
                .build(),
        )

    /** A table that sat down in the evening and pays at [at]. */
    private fun dinnerPaid(at: Instant): BillRow {
        clock.now = evening
        val table = till.open()
        till.orders.addLines(waiter, table, listOf(NewLine(till.menu.item("Pljeskavica"), BigDecimal.ONE)))
        clock.now = at
        val bill = till.bills.billsFor(waiter, table).single()
        val paid = till.bills.takePayment(waiter, bill.id, "CASH", bill.totals.total, null, null)
        till.receipts.issue(waiter, bill.id)
        return paid
    }

    private fun earned() =
        till.reports
            .takings(manager, restaurant, saturday, saturday.plusDays(1))
            .days
            .map { it.revenue.toPlainString() to it.sessions }

    private fun receiptsOn(date: LocalDate) = till.receipts.issuedOn(waiter, restaurant, date).size

    @Test
    fun `a dinner paid after midnight is in that evening's takings and receipts`() {
        dinnerPaid(Instant.parse("2027-10-30T22:20:00Z"))
        // 02:30 comes twice, and 04:30 is still the same night.
        dinnerPaid(Instant.parse("2027-10-31T00:30:00Z"))
        dinnerPaid(Instant.parse("2027-10-31T01:30:00Z"))
        dinnerPaid(Instant.parse("2027-10-31T03:30:00Z"))

        assertEquals(listOf("2400.00" to 4, "0.00" to 0), earned())
        assertEquals(listOf(4, 0), listOf(receiptsOn(saturday), receiptsOn(saturday.plusDays(1))))
        val sold =
            till.reports
                .takings(manager, restaurant, saturday, saturday)
                .bestSellers
                .single()
        assertEquals(Money.of("2400.00"), sold.amount)
    }

    @Test
    fun `money given back the next day is the next day's`() {
        val payment = dinnerPaid(Instant.parse("2027-10-30T22:20:00Z")).payments.single()
        clock.now = Instant.parse("2027-10-31T11:00:00Z")
        till.bills.refund(manager, payment.id, null, "Reklamacija")

        assertEquals(listOf("600.00" to 1, "-600.00" to 0), earned())
    }

    @Test
    fun `the hours a restaurant keeps say when its night ends`() {
        val untilSeven = day(saturday, evening, Instant.parse("2027-10-31T06:00:00Z"))
        val first = materialized(untilSeven)
        days.handle(first)
        dinnerPaid(Instant.parse("2027-10-31T05:30:00Z"))

        assertEquals(listOf("600.00" to 1, "0.00" to 0), earned())

        // They closed early after all, and what was heard before is not heard again.
        days.handle(edited(day(saturday, evening, Instant.parse("2027-10-31T00:00:00Z"))))
        days.handle(first)
        assertEquals(listOf("0.00" to 0, "600.00" to 1), earned())

        days.handle(edited(day(saturday, evening, Instant.parse("2027-10-31T06:00:00Z"), status = "CLOSED")))
        assertEquals(listOf("0.00" to 0, "600.00" to 1), earned())
    }

    @Test
    fun `what has not been paid for has not been sold`() {
        val table = till.open()
        till.orders.addLines(waiter, table, listOf(NewLine(till.menu.item("Vino 0.75"), BigDecimal.ONE)))
        till.bills.billsFor(waiter, table)

        assertEquals(emptyList(), till.reports.takings(manager, restaurant, saturday, saturday).bestSellers)
    }
}
