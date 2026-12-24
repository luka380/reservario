package com.reservario.gateway

import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.gateway.security.EndedSessions
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient
import org.springframework.context.annotation.Import
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import reactor.test.StepVerifier
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.assertEquals
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** What happens to the access tokens already out when a session ends, or a role changes. */
@Tag("integration")
@AutoConfigureWebTestClient
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestIdentityConfiguration::class)
class EndedSessionsIT {
    @Autowired
    private lateinit var client: WebTestClient

    @Autowired
    private lateinit var endedSessions: EndedSessions

    private fun bookingsSeenWith(token: String) =
        client
            .get()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations?date=2026-09-12")
            .header("Authorization", "Bearer $token")
            .exchange()
            .returnResult()
            .status

    private fun tokenOf(
        userId: UUID,
        issuedAt: Instant = Instant.now(),
    ) = TestIdentity.token(userId, scopes = listOf(Fakes.restaurantId to listOf("OWNER")), issuedAt = issuedAt)

    @Test
    fun `a token is worth nothing once its session has been signed out`() {
        val person = UUID.randomUUID()
        val here = tokenOf(person)
        val elsewhere = tokenOf(person)
        assertEquals(HttpStatus.OK, bookingsSeenWith(here))

        client
            .post()
            .uri("/api/auth/logout")
            .header("Authorization", "Bearer $here")
            .exchange()
            .expectStatus()
            .isOk

        assertEquals(HttpStatus.UNAUTHORIZED, bookingsSeenWith(here))
        assertEquals(HttpStatus.OK, bookingsSeenWith(elsewhere), "their other device is still signed in")
    }

    @Test
    fun `signing out everywhere ends the sessions on every device`() {
        val person = UUID.randomUUID()
        val here = tokenOf(person)
        val elsewhere = tokenOf(person, issuedAt = Instant.now().minusSeconds(60))

        client
            .post()
            .uri("/api/auth/logout-everywhere")
            .header("Authorization", "Bearer $here")
            .exchange()
            .expectStatus()
            .isNoContent

        assertEquals(HttpStatus.UNAUTHORIZED, bookingsSeenWith(here))
        assertEquals(HttpStatus.UNAUTHORIZED, bookingsSeenWith(elsewhere))
    }

    /** Kafka may be slow or down, and the page says that the others are signed out. */
    @Test
    fun `a new password ends the other sessions before anybody hears of it`() {
        val person = UUID.randomUUID()
        val elsewhere = tokenOf(person, issuedAt = Instant.now().minusSeconds(60))
        assertEquals(HttpStatus.OK, bookingsSeenWith(elsewhere))

        client
            .post()
            .uri("/api/auth/password/change")
            .header("Authorization", "Bearer ${tokenOf(person)}")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"currentPassword":"stara","newPassword":"nova-lozinka-1"}""")
            .exchange()
            .expectStatus()
            .isNoContent

        assertEquals(HttpStatus.UNAUTHORIZED, bookingsSeenWith(elsewhere))
    }

    @Test
    fun `a change of role or password asks for a new token at once and closes what is open`() {
        listOf("role.revoked", "role.assigned", "password.changed").forEach { change ->
            val person = UUID.randomUUID()
            val old = tokenOf(person, issuedAt = Instant.now().minusSeconds(60))
            val stream =
                client
                    .get()
                    .uri("/api/restaurants/${Fakes.restaurantId}/events")
                    .header("Authorization", "Bearer $old")
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .exchange()
                    .returnResult(String::class.java)
                    .responseBody

            StepVerifier
                .create(stream)
                .then { Thread { Thread.sleep(300).also { endedSessions.follow(changed(person, change)) } }.start() }
                .expectComplete()
                .verify(Duration.ofSeconds(15))

            assertEquals(HttpStatus.UNAUTHORIZED, bookingsSeenWith(old), change)
            assertEquals(HttpStatus.OK, bookingsSeenWith(tokenOf(person)), change)
        }
    }

    @Test
    fun `a token given a moment before the change ends too, and one given a moment after does not`() {
        val person = UUID.randomUUID()
        val second = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val before = tokenOf(person, issuedAt = second.plusMillis(200))
        val after = tokenOf(person, issuedAt = second.plusMillis(900))

        endedSessions.follow(changed(person, "password.changed", at = second.plusMillis(600)))

        assertEquals(HttpStatus.UNAUTHORIZED, bookingsSeenWith(before))
        assertEquals(HttpStatus.OK, bookingsSeenWith(after))
    }

    private fun changed(
        person: UUID,
        change: String,
        at: Instant = Instant.now(),
    ) = EventEnvelope
        .newBuilder()
        .setEventType(change)
        .setStreamId(ProtoUuid.newBuilder().setValue(person.toString()))
        .setOccurredAt(Timestamp.newBuilder().setSeconds(at.epochSecond).setNanos(at.nano))
        .build()

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) = Fakes.serve(registry)
    }
}
