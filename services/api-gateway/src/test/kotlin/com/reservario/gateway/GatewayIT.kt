package com.reservario.gateway

import com.reservario.contracts.common.v1.ActorRef
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.gateway.events.LiveEvents
import com.reservario.platform.security.JwtVerifier
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient
import org.springframework.context.annotation.Import
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import reactor.test.StepVerifier
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/**
 * The edge, end to end.
 *
 * Everything here is a property the browser depends on and no downstream service can provide
 * on its own: where the refresh token lives, what a retry does, what a failure looks like by
 * the time it reaches a person.
 */
@Tag("integration")
@AutoConfigureWebTestClient
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestIdentityConfiguration::class)
class GatewayIT {
    @Autowired
    private lateinit var client: WebTestClient

    @Autowired
    private lateinit var events: LiveEvents

    private val ownerToken = TestIdentity.token(Fakes.userId, scopes = listOf(Fakes.restaurantId to listOf("OWNER")))
    private val strangerToken = TestIdentity.token(UUID.randomUUID(), scopes = listOf(UUID.randomUUID() to listOf("OWNER")))

    @BeforeEach
    fun reset() {
        Fakes.reset()
    }

    // ---- sessions ---------------------------------------------------------

    @Test
    fun `signing in puts the refresh token in a cookie and never in the body`() {
        val response =
            client
                .post()
                .uri("/api/auth/login")
                .bodyValue(mapOf("email" to "marko@example.com", "password" to "tajna"))
                .exchange()
                .expectStatus()
                .isOk
                .expectBody()
                .jsonPath("$.accessToken")
                .isNotEmpty
                .jsonPath("$.profile.displayName")
                .isEqualTo("Marko Petrović")
                // The profile is protobuf JSON, like every other response, so the client's
                // generated types describe this endpoint the same way as the rest. A bare
                // string id here would be a second, quietly different definition of a user.
                .jsonPath("$.profile.id.value")
                .isEqualTo(Fakes.userId.toString())
                .jsonPath("$.refreshToken")
                .doesNotExist()
                .returnResult()

        val cookie = response.responseCookies["reservario_refresh"]?.firstOrNull()
        assertNotNull(cookie, "the refresh token should come back as a cookie")
        assertTrue(cookie.isHttpOnly, "script must not be able to read it")
        assertTrue(cookie.isSecure)
        assertEquals("Strict", cookie.sameSite)
        assertEquals("/api/auth", cookie.path, "it should never be sent to any other route")
    }

    @Test
    fun `wrong credentials are 401, not 403`() {
        client
            .post()
            .uri("/api/auth/login")
            .bodyValue(mapOf("email" to "marko@example.com", "password" to "netačno"))
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.UNAUTHORIZED)
            .expectBody()
            .jsonPath("$.title")
            .isEqualTo("UNAUTHENTICATED")
    }

    /** The caller's mistake, so not a 500 — and not an error in the log that somebody has to read. */
    @Test
    fun `an address or a method that does not exist is a 4xx problem`() {
        client
            .get()
            .uri("/api/nothing-here")
            .exchange()
            .expectStatus()
            .isNotFound
            .expectBody()
            .jsonPath("$.title")
            .isEqualTo("NOT_FOUND")

        client
            .delete()
            .uri("/api/auth/login")
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.METHOD_NOT_ALLOWED)
    }

    @Test
    fun `refreshing without the cookie is refused`() {
        client
            .post()
            .uri("/api/auth/refresh")
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `refreshing with the cookie returns a new access token`() {
        client
            .post()
            .uri("/api/auth/refresh")
            .cookie("reservario_refresh", Fakes.REFRESH_TOKEN)
            .exchange()
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.accessToken")
            .isNotEmpty
    }

    @Test
    fun `signing out clears the cookie`() {
        val response =
            client
                .post()
                .uri("/api/auth/logout")
                .cookie("reservario_refresh", Fakes.REFRESH_TOKEN)
                .exchange()
                .expectStatus()
                .isOk
                .returnResult(String::class.java)

        assertEquals("", response.responseCookies["reservario_refresh"]?.firstOrNull()?.value)
    }

    /** The first answer was lost with the page that asked, and this is how the next one says so. */
    @Test
    fun `a page that asks again says it is the same attempt`() {
        client
            .post()
            .uri("/api/auth/refresh")
            .cookie("reservario_refresh", Fakes.REFRESH_TOKEN)
            .bodyValue(mapOf("attemptId" to "pokušaj-1"))
            .exchange()
            .expectStatus()
            .isOk

        assertEquals(listOf("pokušaj-1"), Fakes.refreshAttempts)
    }

    /** Remembered answers are handed to whoever asks next with the same key. A session is not. */
    @Test
    fun `an answer with somebody's session in it is never replayed`() {
        val answers =
            (1..2).map {
                client
                    .post()
                    .uri("/api/auth/login")
                    .header("X-Forwarded-For", "203.0.113.9")
                    .header("Idempotency-Key", "1")
                    .bodyValue(mapOf("email" to "marko@example.com", "password" to "tajna"))
                    .exchange()
                    .expectStatus()
                    .isOk
                    .expectHeader()
                    .doesNotExist("Idempotent-Replay")
                    .returnResult(String::class.java)
            }

        assertEquals(2, answers.size)
        assertEquals(2, Fakes.signInAddresses.size)
    }

    // ---- who may do what --------------------------------------------------

    @Test
    fun `browsing restaurants needs no token at all`() {
        client
            .get()
            .uri("/api/restaurants")
            .exchange()
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.restaurants[0].name")
            .isEqualTo("Kod Marka")
    }

    @Test
    fun `a protected route without a token is 401`() {
        client
            .get()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `an expired token is 401 so the client knows to refresh`() {
        val expired =
            TestIdentity.token(
                Fakes.userId,
                scopes = listOf(Fakes.restaurantId to listOf("OWNER")),
                expiresAt =
                    Instant.now().minusSeconds(60),
            )

        client
            .get()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $expired")
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `a role at one restaurant grants nothing at another`() {
        client
            .get()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $strangerToken")
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.FORBIDDEN)
            .expectBody()
            .jsonPath("$.permission")
            .isEqualTo("reservation:read")
    }

    @Test
    fun `the client can ask what it is allowed to do`() {
        client
            .get()
            .uri("/api/me/permissions?restaurantId=${Fakes.restaurantId}")
            .header("Authorization", "Bearer $ownerToken")
            .exchange()
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.roles[0]")
            .isEqualTo("OWNER")
            .jsonPath("$.permissions")
            .value<List<String>> { assertTrue("reservation:create" in it) }
    }

    @Test
    fun `a guest books without an account, but not on the strength of one that ran out`() {
        val booking = mapOf("partySize" to 2, "contactName" to "Ana")
        val runOut = TestIdentity.token(Fakes.userId, expiresAt = Instant.now().minusSeconds(60))

        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .bodyValue(booking)
            .exchange()
            .expectStatus()
            .isCreated
        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $runOut")
            .bodyValue(booking)
            .exchange()
            .expectStatus()
            .isUnauthorized
    }

    @Test
    fun `a photo is sent as what it is and nothing else`() {
        client
            .get()
            .uri("/api/restaurants/${Fakes.restaurantId}/photos/${UUID.randomUUID()}")
            .exchange()
            .expectStatus()
            .isOk
            .expectHeader()
            .contentType(MediaType.IMAGE_PNG)
            .expectHeader()
            .valueEquals("X-Content-Type-Options", "nosniff")
            .expectBody()
            .consumeWith { assertContentEquals(byteArrayOf(1, 2, 3), it.responseBody) }
    }

    // ---- failures a guest has to act on -----------------------------------

    @Test
    fun `a taken table comes back as a conflict with other times to offer`() {
        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $ownerToken")
            .bodyValue(mapOf("partySize" to 2, "contactName" to "zauzeto"))
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.CONFLICT)
            .expectBody()
            .jsonPath("$.title")
            .isEqualTo("SLOT_TAKEN")
            .jsonPath("$.alternatives")
            .isEqualTo("19:30,20:00")
    }

    @Test
    fun `a party nothing seats reports the largest table in the room`() {
        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $ownerToken")
            .bodyValue(mapOf("partySize" to 20, "contactName" to "Ana"))
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            .expectBody()
            .jsonPath("$.max")
            .isEqualTo("8")
    }

    @Test
    fun `an unparseable date is rejected before any service is called`() {
        client
            .get()
            .uri("/api/restaurants/${Fakes.restaurantId}/availability?date=juce&partySize=2")
            .exchange()
            .expectStatus()
            .isBadRequest
            .expectBody()
            .jsonPath("$.field")
            .isEqualTo("date")
    }

    @Test
    fun `tables that would have to be joined are only for staff to look for`() {
        client
            .get()
            .uri("/api/restaurants/${Fakes.restaurantId}/availability?date=2026-09-12&partySize=20&forStaff=true")
            .exchange()
            .expectStatus()
            .isUnauthorized
    }

    // ---- pressing the button twice ----------------------------------------

    @Test
    fun `the same key books once and replays the same answer with the same status`() {
        val body = mapOf("partySize" to 2, "contactName" to "Ana Jovanović")
        val key = UUID.randomUUID().toString()

        val first =
            client
                .post()
                .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
                .header("Authorization", "Bearer $ownerToken")
                .header("Idempotency-Key", key)
                .bodyValue(body)
                .exchange()
                .expectStatus()
                .isCreated
                .expectBody()
                .returnResult()

        val second =
            client
                .post()
                .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
                .header("Authorization", "Bearer $ownerToken")
                .header("Idempotency-Key", key)
                .bodyValue(body)
                .exchange()
                .expectStatus()
                .isCreated
                .expectHeader()
                .valueEquals("Idempotent-Replay", "true")
                .expectBody()
                .returnResult()

        assertEquals(1, Fakes.reservationCalls.get(), "the second attempt must not reach the service")
        assertEquals(
            String(first.responseBody!!),
            String(second.responseBody!!),
            "the guest must see the same booking, not a second one",
        )
    }

    @Test
    fun `the same key with a different booking is refused rather than answered wrongly`() {
        val key = UUID.randomUUID().toString()

        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $ownerToken")
            .header("Idempotency-Key", key)
            .bodyValue(mapOf("partySize" to 2, "contactName" to "Ana"))
            .exchange()
            .expectStatus()
            .isCreated

        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $ownerToken")
            .header("Idempotency-Key", key)
            .bodyValue(mapOf("partySize" to 6, "contactName" to "Ana"))
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            .expectBody()
            .jsonPath("$.title")
            .isEqualTo("IDEMPOTENCY_KEY_REUSE")
    }

    @Test
    fun `a failed attempt releases its key so the guest can fix it and retry`() {
        val key = UUID.randomUUID().toString()

        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $ownerToken")
            .header("Idempotency-Key", key)
            .bodyValue(mapOf("partySize" to 20, "contactName" to "Ana"))
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)

        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $ownerToken")
            .header("Idempotency-Key", key)
            .bodyValue(mapOf("partySize" to 4, "contactName" to "Ana"))
            .exchange()
            .expectStatus()
            .isCreated
    }

    @Test
    fun `two callers may use the same idempotency key without seeing each other`() {
        val shared = "1"
        val other = TestIdentity.token(UUID.randomUUID(), scopes = listOf(Fakes.restaurantId to listOf("HOST")))

        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $ownerToken")
            .header("Idempotency-Key", shared)
            .bodyValue(mapOf("partySize" to 2, "contactName" to "Ana"))
            .exchange()
            .expectStatus()
            .isCreated

        // A different person, the same naive key, a different booking: theirs must go through
        // rather than replay or collide with the first.
        client
            .post()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Authorization", "Bearer $other")
            .header("Idempotency-Key", shared)
            .bodyValue(mapOf("partySize" to 6, "contactName" to "Marko"))
            .exchange()
            .expectStatus()
            .isCreated
            .expectBody()
            .jsonPath("$.contactName")
            .isEqualTo("Marko")

        assertEquals(2, Fakes.reservationCalls.get(), "both bookings must reach the service")
    }

    // ---- shouting at the door ---------------------------------------------

    private fun guess(
        from: String,
        token: String? = null,
    ): HttpStatusCode =
        client
            .post()
            .uri("/api/auth/login")
            .header("X-Forwarded-For", from)
            .headers { headers -> token?.let { headers.set("Authorization", "Bearer $it") } }
            .bodyValue(mapOf("email" to "marko@example.com", "password" to "netačno"))
            .exchange()
            .returnResult(String::class.java)
            .status

    /** A new made-up token used to start a new count every time, and so did a new account. */
    @Test
    fun `repeated sign-in attempts are throttled, whatever they say they are`() {
        val nobody = (1..8).map { guess(from = "203.0.113.1") }
        val madeUp = (1..8).map { guess(from = "203.0.113.2", token = "izmišljen-$it".filter { c -> c.code < 128 }) }
        val accounts = (1..8).map { guess(from = "203.0.113.3", token = TestIdentity.token(UUID.randomUUID())) }

        listOf(nobody, madeUp, accounts).forEach { answers ->
            assertEquals(List(3) { HttpStatus.TOO_MANY_REQUESTS }, answers.drop(5), "$answers")
        }
        assertEquals(HttpStatus.UNAUTHORIZED, guess(from = "203.0.113.4"), "somebody else is not held up")
        assertEquals("203.0.113.4", Fakes.signInAddresses.last())
    }

    // ---- the live floor ---------------------------------------------------

    @Test
    fun `an event published behind the gateway arrives on the stream`() {
        val received =
            client
                .get()
                .uri("/api/restaurants/${Fakes.restaurantId}/events")
                .header("Authorization", "Bearer $ownerToken")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus()
                .isOk
                .returnResult(String::class.java)
                .responseBody

        StepVerifier
            .create(received)
            .then {
                // Published on another thread, exactly as the Kafka listener would.
                Thread {
                    Thread.sleep(300)
                    events.publish(
                        EventEnvelope
                            .newBuilder()
                            .setEventId(ProtoUuid.newBuilder().setValue(UUID.randomUUID().toString()))
                            .setEventType("reservation.seated")
                            .setRestaurantId(ProtoUuid.newBuilder().setValue(Fakes.restaurantId.toString()))
                            .setStreamId(ProtoUuid.newBuilder().setValue(UUID.randomUUID().toString()))
                            .setActor(ActorRef.newBuilder().setDisplayName("Marko Petrović"))
                            .build(),
                    )
                }.start()
            }.assertNext { payload -> assertTrue(payload.contains("reservation.seated"), "got: $payload") }
            .thenCancel()
            .verify(Duration.ofSeconds(10))
    }

    /**
     * To the second it stops being accepted: ending sooner, the page would come straight back with
     * the same token, and again, until it was refused.
     */
    @Test
    fun `the stream ends when the token does`() {
        val almostOver =
            TestIdentity.token(
                Fakes.userId,
                scopes = listOf(Fakes.restaurantId to listOf("OWNER")),
                expiresAt = Instant.now().minus(JwtVerifier.LEEWAY).plusSeconds(3),
            )

        fun open() =
            client
                .get()
                .uri("/api/restaurants/${Fakes.restaurantId}/events")
                .header("Authorization", "Bearer $almostOver")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()

        val received =
            open()
                .expectStatus()
                .isOk
                .returnResult(String::class.java)
                .responseBody
        StepVerifier.create(received).expectComplete().verify(Duration.ofSeconds(15))

        open().expectStatus().isUnauthorized
    }

    @Test
    fun `a stream for a restaurant the caller does not work at is refused`() {
        client
            .get()
            .uri("/api/restaurants/${UUID.randomUUID()}/events")
            .header("Authorization", "Bearer $ownerToken")
            .accept(MediaType.TEXT_EVENT_STREAM)
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `a rejected request still carries the headers the page needs to read it`() {
        client
            .get()
            .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
            .header("Origin", "http://localhost:5173")
            .exchange()
            .expectStatus()
            .isEqualTo(HttpStatus.UNAUTHORIZED)
            .expectHeader()
            .valueEquals("Access-Control-Allow-Origin", "http://localhost:5173")
    }

    @Test
    fun `a preflight is answered and not counted against any limit`() {
        repeat(10) {
            client
                .options()
                .uri("/api/auth/login")
                .header("Origin", "http://localhost:5173")
                .header("Access-Control-Request-Method", "POST")
                .exchange()
                .expectStatus()
                .isOk
        }
    }

    @Test
    fun `every response carries a correlation id for the logs`() {
        val correlation =
            client
                .get()
                .uri("/api/restaurants")
                .exchange()
                .expectStatus()
                .isOk
                .returnResult(String::class.java)
                .responseHeaders
                .getFirst("X-Correlation-Id")

        assertNotNull(correlation)
        assertEquals(correlation, UUID.fromString(correlation).toString(), "it should be a usable uuid")
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) = Fakes.serve(registry)
    }
}
