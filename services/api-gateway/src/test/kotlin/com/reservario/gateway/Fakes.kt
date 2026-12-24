package com.reservario.gateway

import com.google.protobuf.ByteString
import com.google.protobuf.Empty
import com.reservario.contracts.common.v1.Uuid
import com.reservario.contracts.identity.v1.AuthTokens
import com.reservario.contracts.identity.v1.AuthenticateRequest
import com.reservario.contracts.identity.v1.ChangePasswordRequest
import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.contracts.identity.v1.RefreshRequest
import com.reservario.contracts.identity.v1.RestaurantScope
import com.reservario.contracts.identity.v1.RevokeRequest
import com.reservario.contracts.identity.v1.UserProfile
import com.reservario.contracts.reservation.v1.CreateReservationRequest
import com.reservario.contracts.reservation.v1.ListReservationsRequest
import com.reservario.contracts.reservation.v1.ListReservationsResponse
import com.reservario.contracts.reservation.v1.Reservation
import com.reservario.contracts.reservation.v1.ReservationServiceGrpcKt
import com.reservario.contracts.restaurant.v1.GetPhotoRequest
import com.reservario.contracts.restaurant.v1.ListRestaurantsRequest
import com.reservario.contracts.restaurant.v1.ListRestaurantsResponse
import com.reservario.contracts.restaurant.v1.PhotoContent
import com.reservario.contracts.restaurant.v1.Restaurant
import com.reservario.contracts.restaurant.v1.RestaurantServiceGrpcKt
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.GrpcErrorMapping
import com.reservario.platform.testing.Containers
import io.grpc.ServerBuilder
import kotlinx.coroutines.awaitCancellation
import org.springframework.test.context.DynamicPropertyRegistry
import org.testcontainers.containers.GenericContainer
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Stand-ins for the services behind the gateway.
 *
 * They are deliberately dumb. What is under test is the edge: the cookie, the pre-check, the
 * idempotency key and the error translation. A real reservation-service would only make the
 * failures harder to read.
 */
object Fakes {
    val restaurantId: UUID = UUID.fromString("11111111-1111-7111-8111-111111111111")
    val userId: UUID = UUID.fromString("55555555-5555-7555-8555-555555555555")
    const val REFRESH_TOKEN = "opaque-refresh-token"
    const val WEB_ORIGIN = "http://pages.example"

    val reservationCalls = AtomicInteger()
    val refreshAttempts = CopyOnWriteArrayList<String>()
    val signInAddresses = CopyOnWriteArrayList<String>()

    fun reset() {
        reservationCalls.set(0)
        refreshAttempts.clear()
        signInAddresses.clear()
    }

    /** Points a gateway under test at these, at a Redis and at no Kafka. */
    fun serve(
        registry: DynamicPropertyRegistry,
        redis: GenericContainer<*> = Containers.redis,
    ) {
        val server =
            ServerBuilder
                .forPort(0)
                .addService(Identity())
                .addService(Restaurants())
                .addService(Reservations())
                .build()
                .start()
        registry.add("spring.data.redis.host") { redis.host }
        registry.add("spring.data.redis.port") { redis.firstMappedPort }
        registry.add("spring.kafka.listener.auto-startup") { "false" }
        registry.add("reservario.feed.check-ms") { "3600000" }
        // Whatever the machine that runs this has set for itself.
        registry.add("reservario.web.origins") { WEB_ORIGIN }
        // The test client itself, so that a test can say where a request comes from.
        registry.add("reservario.trusted-proxies") { "127.0.0.0/8,::1" }
        listOf("identity", "restaurant", "reservation", "ordering", "timeline", "notification").forEach { service ->
            registry.add("reservario.services.$service.host") { "localhost" }
            registry.add("reservario.services.$service.port") { server.port }
        }
    }

    private fun uuid(value: UUID) = Uuid.newBuilder().setValue(value.toString()).build()

    private fun profile() =
        UserProfile
            .newBuilder()
            .setId(uuid(userId))
            .setEmail("marko@example.com")
            .setDisplayName("Marko Petrović")
            .setPermVersion(1)
            .setEmailVerified(true)
            .addScopes(
                RestaurantScope
                    .newBuilder()
                    .setRestaurantId(uuid(restaurantId))
                    .addRoles("OWNER"),
            ).build()

    class Identity : IdentityServiceGrpcKt.IdentityServiceCoroutineImplBase() {
        override suspend fun authenticate(request: AuthenticateRequest): AuthTokens {
            signInAddresses += request.ip
            if (request.password != "tajna") {
                throw GrpcErrorMapping.asStatusException(DomainError.Unauthenticated("Pogrešan email ili lozinka"))
            }
            return tokens()
        }

        override suspend fun refresh(request: RefreshRequest): AuthTokens {
            refreshAttempts += request.attemptId
            if (request.refreshToken != REFRESH_TOKEN) {
                throw GrpcErrorMapping.asStatusException(DomainError.Unauthenticated("Sesija je opozvana"))
            }
            return tokens()
        }

        override suspend fun revoke(request: RevokeRequest): Empty = Empty.getDefaultInstance()

        override suspend fun changePassword(request: ChangePasswordRequest): Empty = Empty.getDefaultInstance()

        override suspend fun getMe(request: Empty): UserProfile = profile()

        private fun tokens() =
            AuthTokens
                .newBuilder()
                .setAccessToken(TestIdentity.token(userId, scopes = listOf(restaurantId to listOf("OWNER"))))
                .setRefreshToken(REFRESH_TOKEN)
                .setExpiresInSeconds(900)
                .setProfile(profile())
                .build()
    }

    class Restaurants : RestaurantServiceGrpcKt.RestaurantServiceCoroutineImplBase() {
        override suspend fun listRestaurants(request: ListRestaurantsRequest): ListRestaurantsResponse =
            ListRestaurantsResponse
                .newBuilder()
                .addRestaurants(
                    Restaurant
                        .newBuilder()
                        .setId(uuid(restaurantId))
                        .setSlug("kod-marka")
                        .setName("Kod Marka")
                        .setCity("Novi Sad")
                        .setCurrency("RSD"),
                ).build()

        override suspend fun getPhoto(request: GetPhotoRequest): PhotoContent =
            PhotoContent
                .newBuilder()
                .setContentType("image/png")
                .setContent(ByteString.copyFrom(byteArrayOf(1, 2, 3)))
                .build()
    }

    class Reservations : ReservationServiceGrpcKt.ReservationServiceCoroutineImplBase() {
        override suspend fun createReservation(request: CreateReservationRequest): Reservation {
            val attempt = reservationCalls.incrementAndGet()
            if (request.partySize > 8) {
                throw GrpcErrorMapping.asStatusException(DomainError.PartyTooLarge(8))
            }
            if (request.contactName == "nikad") awaitCancellation()
            if (request.contactName == "zauzeto") {
                throw GrpcErrorMapping.asStatusException(DomainError.SlotTaken(listOf("19:30", "20:00")))
            }
            return Reservation
                .newBuilder()
                .setId(uuid(UUID.randomUUID()))
                .setRestaurantId(request.restaurantId)
                .setCode("RSV-$attempt")
                .setPartySize(request.partySize)
                .setContactName(request.contactName)
                .setStatus("CONFIRMED")
                .build()
        }

        override suspend fun listReservations(request: ListReservationsRequest): ListReservationsResponse =
            ListReservationsResponse.getDefaultInstance()
    }
}
