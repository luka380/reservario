package com.reservario.notification

import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.reservation.v1.Guest
import com.reservario.contracts.reservation.v1.Reservation
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.notification.application.EmailDispatcher
import com.reservario.notification.application.NotificationService
import com.reservario.notification.application.ReminderJob
import com.reservario.notification.infrastructure.EmailRepository
import com.reservario.notification.infrastructure.NotificationRepository
import com.reservario.notification.infrastructure.ReservationEventConsumer
import com.reservario.notification.infrastructure.RestaurantEventConsumer
import com.reservario.notification.infrastructure.RestaurantNames
import com.reservario.notification.infrastructure.UpcomingRepository
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.messaging.IdempotentConsumer
import com.reservario.platform.testing.Containers
import jakarta.mail.internet.MimeMessage
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.restaurant.v1.Restaurant as ProtoRestaurant

@Tag("integration")
class NotificationIT {
    private val dataSource = Containers.migrated("notification_it", "classpath:db/shared", "classpath:db/migration")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val clock = Clock.systemUTC()

    private val notifications = NotificationRepository(jdbc)
    private val emails = EmailRepository(jdbc)
    private val upcoming = UpcomingRepository(jdbc)
    private val service = NotificationService(notifications, emails)
    private val restaurantNames = RestaurantNames(jdbc)
    private val consumer =
        ReservationEventConsumer(service, upcoming, IdempotentConsumer(jdbc), transactions, restaurantNames)
    private val restaurantConsumer = RestaurantEventConsumer(restaurantNames, IdempotentConsumer(jdbc), transactions)

    /** Records what would have been sent, and can be told to fail. */
    private class RecordingMailSender : JavaMailSenderImpl() {
        val sent = ConcurrentLinkedQueue<String>()
        var failWith: Exception? = null

        override fun send(mimeMessage: MimeMessage) {
            failWith?.let { throw it }
            sent += mimeMessage.getRecipients(jakarta.mail.Message.RecipientType.TO).joinToString { it.toString() }
        }
    }

    private val mailSender = RecordingMailSender()
    private val dispatcher = EmailDispatcher(emails, mailSender, transactions, clock, "rezervacije@reservario.local", 20)
    private val reminders = ReminderJob(upcoming, service, transactions, clock, 120)

    private val restaurantId = UUID.randomUUID()

    @BeforeEach
    fun clean() {
        jdbc
            .sql("TRUNCATE notification, email_message, reminder_sent, upcoming_reservation, processed_event")
            .update()
        mailSender.failWith = null
        mailSender.sent.clear()
    }

    private fun protoUuid(id: UUID) = ProtoUuid.newBuilder().setValue(id.toString()).build()

    private fun event(
        change: String,
        userId: UUID? = UUID.randomUUID(),
        email: String? = "ana@example.com",
        seatingAt: Instant = Instant.now().plus(Duration.ofDays(1)),
        reservationId: UUID = UUID.randomUUID(),
    ): EventEnvelope {
        val reservation =
            Reservation
                .newBuilder()
                .setId(protoUuid(reservationId))
                .setCode("RSV-8F3K2")
                .setContactName("Ana Jovanović")
                .setPartySize(4)
                .setStatus(if (change == "cancelled") "CANCELLED" else "CONFIRMED")
                .setSeatingAt(Timestamp.newBuilder().setSeconds(seatingAt.epochSecond).build())
                .addTableLabels("T12")
                .apply {
                    email?.let { setContactEmail(it) }
                    userId?.let { setGuest(Guest.newBuilder().setUserId(protoUuid(it)).build()) }
                }.build()

        return EventEnvelope
            .newBuilder()
            .setEventId(protoUuid(Uuid7.generate()))
            .setEventType("reservation.$change")
            .setRestaurantId(protoUuid(restaurantId))
            .setStreamId(protoUuid(reservationId))
            .setOccurredAt(Timestamp.newBuilder().setSeconds(Instant.now().epochSecond).build())
            .setPayload(
                ProtoAny.pack(
                    ReservationChanged
                        .newBuilder()
                        .setRestaurantId(protoUuid(restaurantId))
                        .setChange(change)
                        .setReservation(reservation)
                        .build(),
                ),
            ).build()
    }

    /** A `restaurant.changed` event, which is the only kind this service listens to. */
    private fun restaurantEvent(name: String): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(protoUuid(Uuid7.generate()))
            .setEventType("restaurant.changed")
            .setRestaurantId(protoUuid(restaurantId))
            .setStreamId(protoUuid(restaurantId))
            .setOccurredAt(Timestamp.newBuilder().setSeconds(Instant.now().epochSecond).build())
            .setPayload(
                ProtoAny.pack(
                    RestaurantChanged
                        .newBuilder()
                        .setRestaurant(
                            ProtoRestaurant
                                .newBuilder()
                                .setId(protoUuid(restaurantId))
                                .setName(name)
                                .setTimezone("Europe/Belgrade")
                                .build(),
                        ).build(),
                ),
            ).build()

    // ---- which restaurant the table is at ----------------------------------

    /**
     * An email has to say where the table is.
     *
     * A reservation event carries a snapshot of the booking but not of the restaurant, and
     * calling restaurant-service here would put it on the path of sending mail. So this
     * service keeps its own copy, built from the events restaurant-service already publishes.
     */
    @Test
    fun `a confirmation names the restaurant once its event has arrived`() {
        restaurantConsumer.record(restaurantEvent("Tri šešira"))

        consumer.handle(event("confirmed"))

        // Claimed once: claiming marks the message in flight, so asking twice finds nothing.
        val subject = emails.claim(10).single().subject
        assertTrue(subject.contains("Tri šešira"), "the subject should name the restaurant, got: $subject")
    }

    @Test
    fun `a confirmation still goes out before that event has arrived`() {
        // A guest whose booking beats the restaurant's own event should still be told. A
        // slightly generic subject beats no email.
        consumer.handle(event("confirmed"))

        assertEquals(1, emails.countByStatus("PENDING"))
    }

    @Test
    fun `a renamed restaurant is reflected in the next email`() {
        restaurantConsumer.record(restaurantEvent("Tri šešira"))
        restaurantConsumer.record(restaurantEvent("Tri šešira — Skadarlija"))

        consumer.handle(event("confirmed"))

        assertTrue(
            emails
                .claim(10)
                .single()
                .subject
                .contains("Skadarlija"),
        )
    }

    // ---- delivery ----------------------------------------------------------

    @Test
    fun `a confirmed booking reaches the guest both ways`() {
        val userId = UUID.randomUUID()

        consumer.handle(event("confirmed", userId = userId))

        val inApp = notifications.list(userId, unreadOnly = false, limit = 10)
        assertEquals(1, inApp.size)
        assertTrue(inApp.single().title.startsWith("Rezervacija potvrđena"))
        assertEquals(1, emails.countByStatus("PENDING"))
    }

    @Test
    fun `a phone booking with no account still gets an email`() {
        consumer.handle(event("confirmed", userId = null))

        assertEquals(1, emails.countByStatus("PENDING"))
        assertEquals(0, countNotifications())
    }

    @Test
    fun `a walk-in with no way to reach the guest produces nothing, and that is fine`() {
        consumer.handle(event("confirmed", userId = null, email = null))

        assertEquals(0, emails.countByStatus("PENDING"))
        assertEquals(0, countNotifications())
    }

    @Test
    fun `redelivering an event does not tell the guest twice`() {
        val duplicate = event("confirmed")

        consumer.handle(duplicate)
        consumer.handle(duplicate)

        assertEquals(1, countNotifications())
        assertEquals(1, emails.countByStatus("PENDING"))
    }

    @Test
    fun `seating a party is not something the guest needs an email about`() {
        consumer.handle(event("seated"))

        assertEquals(0, emails.countByStatus("PENDING"))
        assertEquals(0, countNotifications())
    }

    @Test
    fun `a cancellation is delivered`() {
        val userId = UUID.randomUUID()

        consumer.handle(event("cancelled", userId = userId))

        assertTrue(
            notifications
                .list(userId, false, 10)
                .single()
                .title
                .startsWith("Rezervacija otkazana"),
        )
    }

    // ---- sending -----------------------------------------------------------

    @Test
    fun `queued mail is sent and marked`() {
        consumer.handle(event("confirmed"))

        val sent = dispatcher.sendBatch()

        assertEquals(1, sent)
        assertEquals(1, emails.countByStatus("SENT"))
        assertEquals(listOf("ana@example.com"), mailSender.sent.toList())
    }

    @Test
    fun `a mail server that is down does not lose the message`() {
        consumer.handle(event("confirmed"))
        mailSender.failWith = IllegalStateException("connection refused")

        dispatcher.sendBatch()

        // Still pending, with one attempt recorded, ready for the next sweep.
        assertEquals(1, emails.countByStatus("PENDING"))
        assertEquals(1, attempts())
    }

    @Test
    fun `a message that keeps failing is eventually given up on`() {
        consumer.handle(event("confirmed"))
        mailSender.failWith = IllegalStateException("connection refused")

        repeat(5) { dispatcher.sendBatch() }

        assertEquals(1, emails.countByStatus("FAILED"))
        assertTrue(lastError().contains("connection refused"))
    }

    @Test
    fun `a message recovers when the mail server comes back`() {
        consumer.handle(event("confirmed"))
        mailSender.failWith = IllegalStateException("connection refused")
        dispatcher.sendBatch()

        mailSender.failWith = null
        val sent = dispatcher.sendBatch()

        assertEquals(1, sent)
        assertEquals(1, emails.countByStatus("SENT"))
    }

    // ---- reminders ---------------------------------------------------------

    @Test
    fun `a booking starting soon earns a reminder`() {
        consumer.handle(event("confirmed", seatingAt = Instant.now().plus(Duration.ofMinutes(90))))

        val sent = reminders.sendDue()

        assertEquals(1, sent)
        assertEquals(2, emails.countByStatus("PENDING"), "the confirmation and the reminder")
    }

    @Test
    fun `a booking further out is left alone`() {
        consumer.handle(event("confirmed", seatingAt = Instant.now().plus(Duration.ofDays(2))))

        assertEquals(0, reminders.sendDue())
    }

    @Test
    fun `running the reminder sweep twice reminds the guest once`() {
        consumer.handle(event("confirmed", seatingAt = Instant.now().plus(Duration.ofMinutes(90))))

        reminders.sendDue()
        val second = reminders.sendDue()

        assertEquals(0, second)
    }

    @Test
    fun `a cancelled booking is not reminded about`() {
        val reservationId = UUID.randomUUID()
        consumer.handle(
            event("confirmed", seatingAt = Instant.now().plus(Duration.ofMinutes(90)), reservationId = reservationId),
        )
        consumer.handle(
            event("cancelled", seatingAt = Instant.now().plus(Duration.ofMinutes(90)), reservationId = reservationId),
        )

        assertEquals(0, reminders.sendDue())
    }

    private fun countNotifications() = jdbc.sql("SELECT count(*) FROM notification").query(Int::class.java).single()

    private fun attempts() = jdbc.sql("SELECT max(attempts) FROM email_message").query(Int::class.java).single()

    private fun lastError() = jdbc.sql("SELECT last_error FROM email_message LIMIT 1").query(String::class.java).single()
}
