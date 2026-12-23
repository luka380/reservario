package com.reservario.notification.infrastructure

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.common.v1.Money
import com.reservario.contracts.ordering.v1.ReceiptIssued
import com.reservario.notification.application.NotificationService
import com.reservario.notification.application.Recipient
import com.reservario.notification.domain.Language
import com.reservario.notification.domain.ReceiptNotice
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.util.Locale

/** Sends a guest who booked the number and the total of the receipt they were given. */
@Component
class OrderingEventConsumer(
    private val notifications: NotificationService,
    private val upcoming: UpcomingRepository,
    private val events: EventReader,
) {
    @KafkaListener(
        topics = [TOPIC],
        groupId = "notification-service-receipts",
        containerFactory = "protobufListenerContainerFactory",
    )
    fun onMessage(payload: ByteArray) {
        events.decode(payload)?.let(::handle)
    }

    /** Exposed so tests can drive the same path without a broker in the way. */
    fun handle(envelope: EventEnvelope) {
        if (envelope.eventType != "receipt.issued") return
        events.once(envelope, TOPIC) {
            val receipt = envelope.payload.unpack(ReceiptIssued::class.java)
            // People who walked in left no address, and there is no booking to look one up in.
            receipt.reservationId
                .toUuidOrNull()
                ?.let(upcoming::find)
                ?.let { guest -> send(receipt, guest) }
        }
    }

    private fun send(
        receipt: ReceiptIssued,
        guest: UpcomingReservation,
    ) = notifications.deliver(
        notice =
            ReceiptNotice(
                restaurantName = guest.restaurantName,
                guestName = guest.contactName,
                receiptNumber = receipt.receiptNumber,
                total = amount(receipt.total, guest.language),
            ),
        restaurantId = guest.restaurantId,
        to = Recipient(guest.guestUserId, guest.contactEmail, guest.language),
        path = guest.path,
    )

    private fun amount(
        money: Money,
        language: Language,
    ): String {
        val value = BigDecimal.valueOf(money.amountMinor, MINOR_DIGITS)
        return "%,.2f %s".format(Locale.forLanguageTag(language.code), value, money.currency)
    }

    private companion object {
        const val TOPIC = "reservario.ordering.events.v1"
        const val MINOR_DIGITS = 2
    }
}
