package com.reservario.restaurant

import com.reservario.contracts.restaurant.v1.CreateRestaurantRequest
import com.reservario.contracts.restaurant.v1.MaterializeRequest
import com.reservario.contracts.restaurant.v1.RestaurantServiceGrpcKt
import com.reservario.contracts.restaurant.v1.ScheduleServiceGrpcKt
import com.reservario.contracts.restaurant.v1.UpsertAreaRequest
import com.reservario.contracts.restaurant.v1.UpsertPlanRequest
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.testing.Containers
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** Who may change what, and that an id from another restaurant does not get round it. */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestIdentityConfiguration::class)
class RestaurantAccessIT {
    @Autowired private lateinit var grpcServer: GrpcServerRunner

    private val channel: ManagedChannel by lazy {
        ManagedChannelBuilder.forAddress("localhost", grpcServer.boundPort).usePlaintext().build()
    }

    private fun restaurants() = RestaurantServiceGrpcKt.RestaurantServiceCoroutineStub(channel)

    private fun schedules() = ScheduleServiceGrpcKt.ScheduleServiceCoroutineStub(channel)

    private fun auth(token: String) = Metadata().apply { put(CallContext.AUTH_HEADER, "Bearer $token") }

    private fun protoUuid(id: UUID) = ProtoUuid.newBuilder().setValue(id.toString()).build()

    /** Creates a restaurant owned by the caller and returns its id plus an owner token. */
    private fun newRestaurant(): Pair<UUID, String> {
        val ownerId = UUID.randomUUID()
        val bootstrapToken = TestIdentity.token(ownerId, scopes = listOf(null to listOf("ADMIN")))
        val created =
            runBlocking {
                restaurants().createRestaurant(
                    CreateRestaurantRequest
                        .newBuilder()
                        .setSlug("kafana-${UUID.randomUUID().toString().takeLast(8)}")
                        .setName("Kafana Tri Šešira")
                        .setTimezone("Europe/Belgrade")
                        .setCity("Beograd")
                        .build(),
                    auth(bootstrapToken),
                )
            }
        val id = UUID.fromString(created.id.value)
        return id to TestIdentity.token(ownerId, scopes = listOf(id to listOf("OWNER")))
    }

    /**
     * Permission is checked against the restaurant in the request. An id belonging to another
     * one has to be refused, or an owner could rename a competitor's room by naming their own
     * restaurant and the other one's area.
     */
    @Test
    fun `an owner cannot change another restaurant's area or schedule by naming its id`() {
        val (mine, myToken) = newRestaurant()
        val (theirs, theirToken) = newRestaurant()

        fun area(
            restaurant: UUID,
            token: String,
            name: String,
            id: ProtoUuid = ProtoUuid.getDefaultInstance(),
        ) = runBlocking {
            restaurants().upsertArea(
                UpsertAreaRequest
                    .newBuilder()
                    .setId(id)
                    .setRestaurantId(protoUuid(restaurant))
                    .setName(name)
                    .build(),
                auth(token),
            )
        }

        fun plan(
            restaurant: UUID,
            token: String,
            name: String,
            id: ProtoUuid = ProtoUuid.getDefaultInstance(),
        ) = runBlocking {
            schedules().upsertPlan(
                UpsertPlanRequest
                    .newBuilder()
                    .setId(id)
                    .setRestaurantId(protoUuid(restaurant))
                    .setName(name)
                    .build(),
                auth(token),
            )
        }
        val theirArea = area(theirs, theirToken, "Sala")
        val theirPlan = plan(theirs, theirToken, "Leto")

        val areaRefusal = assertFailsWith<StatusException> { area(mine, myToken, "Preuzeto", theirArea.id) }
        val planRefusal = assertFailsWith<StatusException> { plan(mine, myToken, "Preuzeto", theirPlan.id) }

        assertEquals(Status.Code.NOT_FOUND, areaRefusal.status.code)
        assertEquals(Status.Code.NOT_FOUND, planRefusal.status.code)
        assertEquals("Bašta", area(theirs, theirToken, "Bašta", theirArea.id).name, "their own edit still works")
    }

    @Test
    fun `only someone who writes the schedule may rebuild it`() {
        val (id, _) = newRestaurant()
        val serverToken = TestIdentity.token(scopes = listOf(id to listOf("SERVER")))
        val request =
            MaterializeRequest
                .newBuilder()
                .setRestaurantId(protoUuid(id))
                .setDays(3)
                .build()

        val anonymous = assertFailsWith<StatusException> { runBlocking { schedules().materialize(request) } }
        val server =
            assertFailsWith<StatusException> { runBlocking { schedules().materialize(request, auth(serverToken)) } }

        assertEquals(Status.Code.UNAUTHENTICATED, anonymous.status.code)
        assertEquals(Status.Code.PERMISSION_DENIED, server.status.code)
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { Containers.postgres.jdbcUrl }
            registry.add("spring.datasource.username") { Containers.postgres.username }
            registry.add("spring.datasource.password") { Containers.postgres.password }
            registry.add("reservario.grpc.port") { 0 }
            registry.add("reservario.identity.grpc-host") { "localhost" }
            registry.add("reservario.identity.grpc-port") { 1 }
            registry.add("reservario.services.reservation") { "localhost:${Neighbours.port}" }
            registry.add("reservario.services.ordering") { "localhost:${Neighbours.port}" }
            registry.add("spring.kafka.listener.auto-startup") { "false" }
        }
    }
}
