package com.reservario.ordering.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.restaurant.v1.BusinessDayMaterialized
import com.reservario.contracts.restaurant.v1.BusinessDayOverridden
import com.reservario.platform.core.time.DayHours
import com.reservario.platform.events.EventReader
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import com.google.protobuf.Timestamp as ProtoTimestamp
import com.reservario.contracts.restaurant.v1.BusinessDay as ProtoBusinessDay

/**
 * Copies the hours of each day, which decide what evening money belongs to.
 *
 * A group of its own, so that a till that has been running for a while reads them from the beginning.
 */
@Component
class BusinessDayConsumer(
    private val replica: HouseReplica,
    private val events: EventReader,
) {
    @KafkaListener(
        topics = [HouseConsumer.TOPIC],
        groupId = "ordering-service-days",
        properties = ["auto.offset.reset=earliest"],
    )
    fun onMessage(payload: ByteArray) {
        events.decode(payload)?.let(::handle)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        val (restaurantId, day) =
            when (envelope.eventType) {
                "businessday.materialized" ->
                    envelope.payload.unpack(BusinessDayMaterialized::class.java).let { it.restaurantId to it.day }
                "businessday.overridden", "businessday.today.edited" ->
                    envelope.payload.unpack(BusinessDayOverridden::class.java).let { it.restaurantId to it.day }
                else -> return
            }
        events.once(envelope, HouseConsumer.TOPIC) {
            replica.saveHours(UUID.fromString(restaurantId.value), LocalDate.of(day.date.year, day.date.month, day.date.day), hoursOf(day))
        }
    }

    private fun hoursOf(day: ProtoBusinessDay): DayHours {
        val windows = day.windowsList.takeIf { day.status == "OPEN" }.orEmpty()
        return DayHours(windows.minOfOrNull { instant(it.opensAt) }, windows.maxOfOrNull { instant(it.closesAt) })
    }

    private fun instant(at: ProtoTimestamp): Instant = Instant.ofEpochSecond(at.seconds, at.nanos.toLong())
}
