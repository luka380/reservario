package com.reservario.ordering.infrastructure

import com.google.protobuf.Timestamp
import com.reservario.contracts.ordering.v1.BillChanged
import com.reservario.contracts.ordering.v1.BillSplit
import com.reservario.contracts.ordering.v1.CourseFired
import com.reservario.contracts.ordering.v1.DiscountApplied
import com.reservario.contracts.ordering.v1.OrderLineChanged
import com.reservario.contracts.ordering.v1.OrderLineVoided
import com.reservario.contracts.ordering.v1.OrderLinesAdded
import com.reservario.contracts.ordering.v1.PaymentRefunded
import com.reservario.contracts.ordering.v1.PaymentTaken
import com.reservario.contracts.ordering.v1.ReceiptIssued
import com.reservario.contracts.ordering.v1.SessionChanged
import com.reservario.ordering.domain.Discount
import com.reservario.ordering.domain.Money
import com.reservario.platform.events.DomainEvents
import com.reservario.platform.messaging.OutboxRepository
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Clock
import java.util.UUID
import com.reservario.contracts.common.v1.Money as ProtoMoney
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.ordering.v1.TableSession as ProtoSession

/** What happens at a table from sitting down to paying. */
@Component
class OrderingEvents(
    outbox: OutboxRepository,
    clock: Clock,
) : DomainEvents(outbox, clock, topic = "reservario.ordering.events.v1", aggregateType = "session")

@Component
class OrderingEventPublisher(
    private val events: OrderingEvents,
) {
    fun sessionChanged(
        session: Session,
        change: String,
    ) {
        events.publish(
            eventType = "session.$change",
            restaurantId = session.restaurantId,
            streamId = session.id,
            payload =
                SessionChanged
                    .newBuilder()
                    .setRestaurantId(uuid(session.restaurantId))
                    .setChange(change)
                    .setSession(
                        ProtoSession
                            .newBuilder()
                            .setId(uuid(session.id))
                            .setRestaurantId(uuid(session.restaurantId))
                            .setGuestCount(session.guestCount)
                            .setStatus(session.status)
                            .addAllTableLabels(session.tables.map { it.label })
                            // reservation-service keeps a walk-in's table off the market by these.
                            .addAllTableUnitIds(session.tables.map { uuid(it.unitId) })
                            .apply { session.reservationId?.let { reservationId = uuid(it) } }
                            .setOpenedAt(
                                Timestamp
                                    .newBuilder()
                                    .setSeconds(session.openedAt.epochSecond)
                                    .setNanos(session.openedAt.nano),
                            ).build(),
                    ).build(),
        )
    }

    fun linesAdded(
        session: Session,
        itemNames: List<String>,
        total: BigDecimal,
    ) {
        events.publish(
            eventType = "order.lines.added",
            restaurantId = session.restaurantId,
            streamId = session.id,
            payload =
                OrderLinesAdded
                    .newBuilder()
                    .setRestaurantId(uuid(session.restaurantId))
                    .setSessionId(uuid(session.id))
                    .addAllItemNames(itemNames)
                    .setTotal(money(total, session.currency))
                    .build(),
        )
    }

    fun lineChanged(
        session: Session,
        itemName: String,
        previous: BigDecimal,
        quantity: BigDecimal,
    ) {
        events.publish(
            eventType = "order.line.changed",
            restaurantId = session.restaurantId,
            streamId = session.id,
            payload =
                OrderLineChanged
                    .newBuilder()
                    .setRestaurantId(uuid(session.restaurantId))
                    .setSessionId(uuid(session.id))
                    .setItemName(itemName)
                    .setPreviousQuantity(previous.stripTrailingZeros().toPlainString())
                    .setQuantity(quantity.stripTrailingZeros().toPlainString())
                    .build(),
        )
    }

    fun lineVoided(
        session: Session,
        itemName: String,
        reason: String,
        authorisedBy: String,
    ) {
        events.publish(
            eventType = "order.line.voided",
            restaurantId = session.restaurantId,
            streamId = session.id,
            payload =
                OrderLineVoided
                    .newBuilder()
                    .setRestaurantId(uuid(session.restaurantId))
                    .setSessionId(uuid(session.id))
                    .setItemName(itemName)
                    .setReason(reason)
                    .setAuthorisedBy(authorisedBy)
                    .build(),
        )
    }

    fun courseFired(
        session: Session,
        courseNo: Int,
    ) {
        events.publish(
            eventType = "order.course.fired",
            restaurantId = session.restaurantId,
            streamId = session.id,
            payload =
                CourseFired
                    .newBuilder()
                    .setRestaurantId(uuid(session.restaurantId))
                    .setSessionId(uuid(session.id))
                    .setCourseNo(courseNo)
                    .build(),
        )
    }

    fun billSplit(
        session: Session,
        mode: String,
        ways: Int,
    ) {
        events.publish(
            eventType = "bill.split",
            restaurantId = session.restaurantId,
            streamId = session.id,
            payload =
                BillSplit
                    .newBuilder()
                    .setRestaurantId(uuid(session.restaurantId))
                    .setSessionId(uuid(session.id))
                    .setMode(mode)
                    .setWays(ways)
                    .build(),
        )
    }

    fun billOpened(
        session: Session,
        bill: BillRow,
    ) = billChanged("bill.opened", session, bill)

    fun billSettled(
        session: Session,
        bill: BillRow,
    ) = billChanged("bill.settled", session, bill)

    private fun billChanged(
        eventType: String,
        session: Session,
        bill: BillRow,
    ) = events.publish(
        eventType = eventType,
        restaurantId = session.restaurantId,
        streamId = session.id,
        payload =
            BillChanged
                .newBuilder()
                .setRestaurantId(uuid(session.restaurantId))
                .setSessionId(uuid(session.id))
                .setBillId(uuid(bill.id))
                .setBillNo(bill.billNo)
                .setTotal(money(bill.totals.total, bill.currency))
                .build(),
    )

    /** [change] is `applied` or `removed`. */
    fun discount(
        session: Session,
        billId: UUID,
        discount: Discount,
        change: String,
    ) = events.publish(
        eventType = "discount.$change",
        restaurantId = session.restaurantId,
        // Everything that happens to a table's money belongs to the table's own history.
        streamId = session.id,
        payload =
            DiscountApplied
                .newBuilder()
                .setRestaurantId(uuid(session.restaurantId))
                .setSessionId(uuid(session.id))
                .setBillId(uuid(billId))
                .setKind(discount.kind.name)
                .setValue(discount.value.toPlainString())
                .setReason(discount.reason)
                .setItemName(
                    session
                        .allLines()
                        .firstOrNull { it.id == discount.orderLineId }
                        ?.itemName
                        .orEmpty(),
                ).build(),
    )

    fun paymentTaken(
        session: Session,
        billId: UUID,
        method: String,
        amount: BigDecimal,
    ) = events.publish(
        eventType = "payment.taken",
        restaurantId = session.restaurantId,
        streamId = session.id,
        payload =
            PaymentTaken
                .newBuilder()
                .setRestaurantId(uuid(session.restaurantId))
                .setSessionId(uuid(session.id))
                .setBillId(uuid(billId))
                .setMethod(method)
                .setAmount(money(amount, session.currency))
                .build(),
    )

    fun paymentRefunded(
        session: Session,
        billId: UUID,
        method: String,
        amount: BigDecimal,
        reason: String,
    ) = events.publish(
        eventType = "payment.refunded",
        restaurantId = session.restaurantId,
        streamId = session.id,
        payload =
            PaymentRefunded
                .newBuilder()
                .setRestaurantId(uuid(session.restaurantId))
                .setSessionId(uuid(session.id))
                .setBillId(uuid(billId))
                .setMethod(method)
                .setAmount(money(amount, session.currency))
                .setReason(reason)
                .build(),
    )

    fun receipt(
        session: Session,
        bill: BillRow,
        number: String,
        reprintCount: Int,
    ) = events.publish(
        eventType = if (reprintCount == 0) "receipt.issued" else "receipt.reprinted",
        restaurantId = session.restaurantId,
        streamId = session.id,
        payload =
            ReceiptIssued
                .newBuilder()
                .setRestaurantId(uuid(session.restaurantId))
                .setSessionId(uuid(session.id))
                .setBillId(uuid(bill.id))
                .setReceiptNumber(number)
                .setTotal(money(bill.totals.total, bill.currency))
                .setReprintCount(reprintCount)
                .apply { session.reservationId?.let { setReservationId(uuid(it)) } }
                .build(),
    )

    private fun uuid(value: UUID) = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private fun money(
        value: BigDecimal,
        currency: String,
    ) = ProtoMoney
        .newBuilder()
        .setAmountMinor(Money.toMinor(value))
        .setCurrency(currency)
        .build()
}
