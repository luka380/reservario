package com.reservario.gateway

import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.Tag
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient
import org.springframework.context.annotation.Import
import org.springframework.http.HttpStatus
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a visitor gets while something behind the gateway takes connections and does not answer. */
@Tag("integration")
@AutoConfigureWebTestClient(timeout = "PT60S")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestIdentityConfiguration::class)
class OutageIT {
    @Autowired
    private lateinit var client: WebTestClient

    private val token = TestIdentity.token(Fakes.userId, scopes = listOf(Fakes.restaurantId to listOf("OWNER")))

    private fun book(
        name: String,
        language: String = "sr",
    ) = client
        .post()
        .uri("/api/restaurants/${Fakes.restaurantId}/reservations")
        .header("Authorization", "Bearer $token")
        .header("Idempotency-Key", UUID.randomUUID().toString())
        .header("Accept-Language", language)
        .bodyValue(mapOf("partySize" to 2, "contactName" to name))
        .exchange()

    private fun <T> within(
        seconds: Long,
        action: () -> T,
    ): T {
        val start = Instant.now()
        val result = action()
        val took = Duration.between(start, Instant.now())
        assertTrue(took < Duration.ofSeconds(seconds), "took $took")
        return result
    }

    @Test
    fun `without Redis a booking is still taken, once and in seconds`() {
        book("Marko").expectStatus().isCreated
        Fakes.reset()

        Containers.whileHung(redis) {
            within(seconds = 4) { book("Marko").expectStatus().isCreated }
            within(seconds = 1) { book("Jelena").expectStatus().isCreated }
        }

        assertEquals(2, Fakes.reservationCalls.get(), "each was booked once")
    }

    @Test
    fun `a service that never answers is given up on, in the reader's language`() {
        listOf("sr" to "Usluga trenutno ne odgovara", "en" to "The service is not answering").forEach { (language, said) ->
            within(seconds = 10) {
                book("nikad", language)
                    .expectStatus()
                    .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                    .expectBody()
                    .jsonPath("$.title")
                    .isEqualTo("UNAVAILABLE")
                    .jsonPath("$.detail")
                    .value<String> { assertTrue(it.startsWith(said), it) }
            }
        }
    }

    companion object {
        private val redis by lazy { Containers.ownRedis() }

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) = Fakes.serve(registry, redis)
    }
}
