package com.reservario.gateway

import com.reservario.contracts.common.v1.ActorRef
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.gateway.events.LiveEvents
import com.reservario.platform.testing.Containers
import io.grpc.Server
import io.grpc.ServerBuilder
import org.junit.jupiter.api.BeforeEach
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
import java.util.UUID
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
                    java.time.Instant
                        .now()
                        .minusSeconds(60),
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

    @Test
    fun `repeated sign-in attempts are throttled`() {
        val attempt = {
            client
                .post()
                .uri("/api/auth/login")
                .header("Authorization", "Bearer $strangerToken")
                .bodyValue(mapOf("email" to "marko@example.com", "password" to "netačno"))
                .exchange()
                .returnResult(String::class.java)
                .status
        }

        val statuses = (1..8).map { attempt() }

        assertTrue(
            statuses.any { it == HttpStatus.TOO_MANY_REQUESTS },
            "eight guesses in a row should hit the limit, got $statuses",
        )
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
        private lateinit var server: Server

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            server =
                ServerBuilder
                    .forPort(0)
                    .addService(Fakes.Identity())
                    .addService(Fakes.Restaurants())
                    .addService(Fakes.Reservations())
                    .build()
                    .start()

            Containers.redis.start()
            registry.add("spring.data.redis.host") { Containers.redisHost() }
            registry.add("spring.data.redis.port") { Containers.redisPort() }
            // Nothing here consumes events; the SSE fan-out has its own test.
            registry.add("spring.kafka.listener.auto-startup") { "false" }

            listOf("identity", "restaurant", "reservation", "ordering", "timeline", "notification").forEach { service ->
                registry.add("reservario.services.$service.host") { "localhost" }
                registry.add("reservario.services.$service.port") { server.port }
            }
        }
    }
}
