package com.reservario.ordering.infrastructure

import com.google.protobuf.Message
import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.ActorRef
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.ordering.v1.BillSplit
import com.reservario.contracts.ordering.v1.CourseFired
import com.reservario.contracts.ordering.v1.DiscountApplied
import com.reservario.contracts.ordering.v1.OrderLineVoided
import com.reservario.contracts.ordering.v1.OrderLinesAdded
import com.reservario.contracts.ordering.v1.PaymentTaken
import com.reservario.contracts.ordering.v1.ReceiptIssued
import com.reservario.contracts.ordering.v1.SessionChanged
import com.reservario.ordering.domain.Money
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.messaging.OutboxRecord
import com.reservario.platform.messaging.OutboxRepository
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.util.UUID
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Money as ProtoMoney
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.ordering.v1.TableSession as ProtoSession

@Component
class OrderingEvents(
    private val outbox: OutboxRepository,
    private val clock: Clock,
) {
    fun publish(
        eventType: String,
        restaurantId: UUID,
        streamId: UUID,
        payload: Message,
    ) {
        val now = Instant.now(clock)
        val eventId = Uuid7.generate()
        val envelope =
            EventEnvelope
                .newBuilder()
                .setEventId(protoUuid(eventId))
                .setEventType(eventType)
                .setRestaurantId(protoUuid(restaurantId))
                .setStreamId(protoUuid(streamId))
                .setOccurredAt(
                    Timestamp
                        .newBuilder()
                        .setSeconds(now.epochSecond)
                        .setNanos(now.nano)
                        .build(),
                ).setActor(ActorRef.newBuilder().setDisplayName(CallContext.actorName().orEmpty()).build())
                .setCorrelationId(protoUuid(CallContext.correlationId()))
                .setPayload(ProtoAny.pack(payload))
                .build()

        outbox.stash(
            OutboxRecord(
                id = eventId,
                aggregateType = "session",
                aggregateId = streamId,
                eventType = eventType,
                topic = TOPIC,
                partitionKey = restaurantId.toString(),
                payload = envelope.toByteArray(),
                headers = mapOf("correlationId" to CallContext.correlationId().toString()),
            ),
        )
    }

    private fun protoUuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()

    companion object {
        const val TOPIC = "reservario.ordering.events.v1"
    }
}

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
                    .setTotal(money(total))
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

    fun discountApplied(
        restaurantId: UUID,
        billId: UUID,
        kind: String,
        value: String,
        reason: String,
    ) {
        events.publish(
            eventType = "discount.applied",
            restaurantId = restaurantId,
            streamId = billId,
            payload =
                DiscountApplied
                    .newBuilder()
                    .setRestaurantId(uuid(restaurantId))
                    .setBillId(uuid(billId))
                    .setKind(kind)
                    .setValue(value)
                    .setReason(reason)
                    .build(),
        )
    }

    fun paymentTaken(
        restaurantId: UUID,
        billId: UUID,
        method: String,
        amount: BigDecimal,
    ) {
        events.publish(
            eventType = "payment.taken",
            restaurantId = restaurantId,
            streamId = billId,
            payload =
                PaymentTaken
                    .newBuilder()
                    .setRestaurantId(uuid(restaurantId))
                    .setBillId(uuid(billId))
                    .setMethod(method)
                    .setAmount(money(amount))
                    .build(),
        )
    }

    fun receiptIssued(
        restaurantId: UUID,
        billId: UUID,
        number: String,
        total: BigDecimal,
    ) {
        events.publish(
            eventType = "receipt.issued",
            restaurantId = restaurantId,
            streamId = billId,
            payload =
                ReceiptIssued
                    .newBuilder()
                    .setRestaurantId(uuid(restaurantId))
                    .setBillId(uuid(billId))
                    .setReceiptNumber(number)
                    .setTotal(money(total))
                    .build(),
        )
    }

    private fun uuid(value: UUID) = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private fun money(value: BigDecimal) =
        ProtoMoney
            .newBuilder()
            .setAmountMinor(Money.toMinor(value))
            .setCurrency("RSD")
            .build()
}
