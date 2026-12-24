package com.reservario.notification

import com.google.protobuf.Message
import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.identity.v1.RoleAssigned
import com.reservario.contracts.ordering.v1.ReceiptIssued
import com.reservario.contracts.reservation.v1.Guest
import com.reservario.contracts.reservation.v1.Reservation
import com.reservario.contracts.reservation.v1.ReservationChanged
import com.reservario.contracts.restaurant.v1.PublishedShift
import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.contracts.restaurant.v1.ShiftCancelled
import com.reservario.contracts.restaurant.v1.ShiftPublished
import com.reservario.notification.application.EmailDispatcher
import com.reservario.notification.application.NotificationService
import com.reservario.notification.application.ReminderJob
import com.reservario.notification.infrastructure.EmailRepository
import com.reservario.notification.infrastructure.NotificationRepository
import com.reservario.notification.infrastructure.OrderingEventConsumer
import com.reservario.notification.infrastructure.ReservationEventConsumer
import com.reservario.notification.infrastructure.RestaurantEventConsumer
import com.reservario.notification.infrastructure.RestaurantNames
import com.reservario.notification.infrastructure.StaffEventConsumer
import com.reservario.notification.infrastructure.UpcomingRepository
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.events.EventReader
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
import com.reservario.contracts.common.v1.Money as ProtoMoney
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
    private val service = NotificationService(notifications, emails, "https://reservario.test/")
    private val restaurantNames = RestaurantNames(jdbc)
    private val reader = EventReader(IdempotentConsumer(jdbc), transactions)
    private val consumer = ReservationEventConsumer(service, upcoming, restaurantNames, reader)
    private val restaurantConsumer = RestaurantEventConsumer(restaurantNames, reader)
    private val staffConsumer = StaffEventConsumer(service, restaurantNames, reader, clock)
    private val receiptConsumer = OrderingEventConsumer(service, upcoming, reader)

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
    private val reminders = ReminderJob(upcoming, restaurantNames, service, transactions, clock, 120)

    private val restaurantId = UUID.randomUUID()

    @BeforeEach
    fun clean() {
        jdbc
            .sql("TRUNCATE notification, email_message, reminder_sent, upcoming_reservation, rep_restaurant, processed_event")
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
        language: String = "sr",
        reason: String = "",
    ): EventEnvelope {
        val reservation =
            Reservation
                .newBuilder()
                .setId(protoUuid(reservationId))
                .setCode("RSV-8F3K2")
                .setContactName("Ana Jovanović")
                .setPartySize(4)
                .setStatus(
                    when (change) {
                        "cancelled", "seated", "completed", "no_show" -> change.uppercase()
                        else -> "CONFIRMED"
                    },
                ).setLanguage(language)
                .setCancelReason(reason)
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
    private fun restaurantEvent(
        name: String,
        timezone: String = "Europe/Belgrade",
    ): EventEnvelope =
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
                                .setTimezone(timezone)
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

    @Test
    fun `a guest whose booking was cancelled reads why`() {
        val userId = UUID.randomUUID()

        consumer.handle(event("cancelled", userId = userId, reason = "Pukla je cev"))
        consumer.handle(event("cancelled", userId = userId, language = "en", reason = "A burst pipe"))
        consumer.handle(event("cancelled", userId = userId))

        val bodies = notifications.list(userId, false, 10).map { it.body }
        assertEquals(1, bodies.count { "Razlog: Pukla je cev" in it })
        assertEquals(1, bodies.count { "Reason: A burst pipe" in it })
        assertEquals(1, bodies.count { "Razlog" !in it && "Reason" !in it })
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

    @Test
    fun `a party already at the table is not reminded to come`() {
        val id = UUID.randomUUID()
        val soon = Instant.now().plus(Duration.ofMinutes(90))
        consumer.handle(event("confirmed", seatingAt = soon, reservationId = id))
        consumer.handle(event("seated", seatingAt = soon, reservationId = id))

        assertEquals(0, reminders.sendDue())
    }

    @Test
    fun `a booking moved after its reminder is reminded about again`() {
        val id = UUID.randomUUID()
        val soon = Instant.now().plus(Duration.ofMinutes(90))
        consumer.handle(event("confirmed", seatingAt = soon, reservationId = id))
        reminders.sendDue()

        consumer.handle(event("modified", seatingAt = soon.plus(Duration.ofMinutes(15)), reservationId = id))

        assertEquals(1, reminders.sendDue())
    }

    // ---- languages and links ------------------------------------------------

    @Test
    fun `a guest who reads English is written to in English, with a way back to the booking`() {
        val guest = UUID.randomUUID()

        consumer.handle(event("confirmed", userId = guest, language = "en"))

        val mail = emails.claim(10).single()
        assertTrue(mail.subject.startsWith("Booking confirmed"), mail.subject)
        assertTrue(mail.html.contains("https://reservario.test/rezervacija/RSV-8F3K2"), mail.html)
        assertEquals("/rezervacija/RSV-8F3K2", notifications.list(guest, false, 10).single().link)
    }

    @Test
    fun `times are told by the restaurant's clock`() {
        restaurantConsumer.record(restaurantEvent("Reykjavíkur Bistro", "Atlantic/Reykjavik"))

        consumer.handle(event("confirmed", seatingAt = Instant.parse("2027-07-01T17:00:00Z")))

        assertTrue(
            emails
                .claim(10)
                .single()
                .html
                .contains("17:00"),
        )
    }

    @Test
    fun `a guest waiting outside is told that their table is ready`() {
        val guest = UUID.randomUUID()

        consumer.handle(event("table_ready", userId = guest))

        assertTrue(
            notifications
                .list(guest, false, 10)
                .single()
                .title
                .startsWith("Vaš sto je spreman"),
        )
    }

    // ---- receipts -----------------------------------------------------------

    private fun receipt(reservationId: UUID?) =
        envelope(
            "receipt.issued",
            ReceiptIssued
                .newBuilder()
                .setRestaurantId(protoUuid(restaurantId))
                .setReceiptNumber("2027-000042")
                .setTotal(ProtoMoney.newBuilder().setAmountMinor(123450).setCurrency("RSD"))
                .apply { reservationId?.let { setReservationId(protoUuid(it)) } }
                .build(),
        )

    @Test
    fun `a guest who booked gets the receipt's number and total, once`() {
        val id = UUID.randomUUID()
        consumer.handle(event("confirmed", reservationId = id))
        emails.claim(10).forEach { emails.markSent(it.id, Instant.now()) }
        val issued = receipt(id)

        receiptConsumer.handle(issued)
        receiptConsumer.handle(issued)
        receiptConsumer.handle(receipt(null))

        val mail = emails.claim(10).single()
        assertTrue(mail.html.contains("2027-000042") && mail.html.contains("1.234,50 RSD"), mail.html)
    }

    // ---- staff --------------------------------------------------------------

    private fun shift(
        user: UUID,
        startsIn: Duration = Duration.ofDays(1),
    ) = Instant.now().plus(startsIn).let { from ->
        PublishedShift
            .newBuilder()
            .setUserId(protoUuid(user))
            .setStartsAt(Timestamp.newBuilder().setSeconds(from.epochSecond))
            .setEndsAt(Timestamp.newBuilder().setSeconds(from.plus(Duration.ofHours(8)).epochSecond))
            .build()
    }

    @Test
    fun `everybody on a published schedule hears about their own shifts, and about nobody's old ones`() {
        val marko = UUID.randomUUID()
        val jelena = UUID.randomUUID()
        val published =
            envelope(
                "shift.published",
                ShiftPublished
                    .newBuilder()
                    .setRestaurantId(protoUuid(restaurantId))
                    .addShifts(shift(marko))
                    .addShifts(shift(jelena))
                    .addShifts(shift(jelena, startsIn = Duration.ofDays(-3)))
                    .build(),
            )

        staffConsumer.handle(published)
        staffConsumer.handle(published)

        assertEquals(1, notifications.unreadCount(marko))
        assertEquals(1, notifications.unreadCount(jelena))
        assertEquals("/moje-smene", notifications.list(marko, false, 10).single().link)
    }

    @Test
    fun `only a shift somebody was told about is called off`() {
        val marko = UUID.randomUUID()
        listOf(true, false).forEach { wasPublished ->
            staffConsumer.handle(
                envelope(
                    "shift.cancelled",
                    ShiftCancelled
                        .newBuilder()
                        .setRestaurantId(protoUuid(restaurantId))
                        .setShift(shift(marko))
                        .setWasPublished(wasPublished)
                        .build(),
                ),
            )
        }

        assertTrue(
            notifications
                .list(marko, false, 10)
                .single()
                .title
                .startsWith("Smena otkazana"),
        )
    }

    @Test
    fun `somebody given a role at a restaurant is told, and a new guest is not`() {
        restaurantConsumer.record(restaurantEvent("Tri šešira"))
        val marko = UUID.randomUUID()
        listOf("RESTAURANT", "GLOBAL").forEach { scope ->
            staffConsumer.handle(
                envelope(
                    "role.assigned",
                    RoleAssigned
                        .newBuilder()
                        .setUserId(protoUuid(marko))
                        .setRoleKey("SERVER")
                        .setScopeType(scope)
                        .setScopeId(protoUuid(restaurantId))
                        .build(),
                ),
            )
        }

        assertTrue(
            notifications
                .list(marko, false, 10)
                .single()
                .body
                .contains("Tri šešira: konobar"),
        )
    }

    // ---- whose it is --------------------------------------------------------

    @Test
    fun `nobody can mark somebody else's notification as read`() {
        val guest = UUID.randomUUID()
        consumer.handle(event("confirmed", userId = guest))
        val id = notifications.list(guest, false, 10).single().id

        assertEquals(0, notifications.markRead(UUID.randomUUID(), id))
        assertEquals(1, notifications.unreadCount(guest))
        assertEquals(1, notifications.markRead(guest, id))
    }

    private fun envelope(
        type: String,
        payload: Message,
    ): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(protoUuid(Uuid7.generate()))
            .setEventType(type)
            .setPayload(ProtoAny.pack(payload))
            .build()

    private fun countNotifications() = jdbc.sql("SELECT count(*) FROM notification").query(Int::class.java).single()

    private fun attempts() = jdbc.sql("SELECT max(attempts) FROM email_message").query(Int::class.java).single()

    private fun lastError() = jdbc.sql("SELECT last_error FROM email_message LIMIT 1").query(String::class.java).single()
}
