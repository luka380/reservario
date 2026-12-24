package com.reservario.reservation

import com.google.protobuf.Timestamp
import com.reservario.contracts.reservation.v1.CreateReservationRequest
import com.reservario.contracts.reservation.v1.ListReservationsRequest
import com.reservario.contracts.reservation.v1.ReservationServiceGrpcKt
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.grpc.GrpcErrorMapping
import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.testing.TestTokens
import com.reservario.reservation.infrastructure.ReservationProtos
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.StatusException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Many bookings in the same moment, over the wire, with the threads and the connections that the
 * running service has.
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BurstOfBookingsIT {
    private val world = ReservationWorld("burst_of_bookings_it", pooled = true)
    private val server = GrpcServerRunner(port = 0, services = listOf(world.service)).also { it.start() }
    private val channel = ManagedChannelBuilder.forAddress("localhost", server.boundPort).usePlaintext().build()
    private val client = ReservationServiceGrpcKt.ReservationServiceCoroutineStub(channel)

    @AfterAll
    fun stop() {
        channel.shutdownNow()
        server.stop()
    }

    @BeforeEach
    fun clean() = world.clean()

    private fun roomOf(tables: Int) = world.restaurant().also { room -> (1..tables).forEach { room.addTable("X$it", seats = 4) } }

    private fun host(restaurant: TestRestaurant) =
        Metadata().apply { put(CallContext.AUTH_HEADER, "Bearer ${TestTokens.sign(scopes = listOf(restaurant.id to listOf("HOST")))}") }

    private fun aCall(restaurant: TestRestaurant) =
        CreateReservationRequest
            .newBuilder()
            .setRestaurantId(ReservationProtos.uuid(restaurant.id))
            .setDate(ReservationProtos.date(restaurant.date))
            .setSeatingAt(Timestamp.newBuilder().setSeconds(restaurant.seatingAt.epochSecond))
            .setPartySize(4)
            .setSource("PHONE")
            .setContactName("Gost")
            .setContactPhone("+381601234567")
            .build()

    /** How many of [size] sent at once get a table. Anything but a table or "taken" is a failure. */
    private suspend fun burst(
        restaurant: TestRestaurant,
        size: Int,
    ): Int =
        coroutineScope {
            val token = host(restaurant)
            (1..size)
                .map {
                    async(Dispatchers.IO) {
                        try {
                            client.createReservation(aCall(restaurant), token)
                            "BOOKED"
                        } catch (e: StatusException) {
                            e.trailers?.get(GrpcErrorMapping.CODE_KEY) ?: e.status.toString()
                        }
                    }
                }.awaitAll()
                .also { assertEquals(emptySet(), it.toSet() - setOf("BOOKED", "SLOT_TAKEN"), "of $size at once: $it") }
                .count { it == "BOOKED" }
        }

    @Test
    fun `everybody who fits gets a table, and the rest are told that it is full`() {
        val inTurn = roomOf(10).let { room -> (1..30).count { runCatching { world.book(room, party = 4, source = "PHONE") }.isSuccess } }

        runBlocking {
            listOf(2, 3, 5, 10, 20, 30, 2, 4, 8, 15, 28, 30).forEach { size ->
                val room = roomOf(10)

                assertEquals(minOf(size, inTurn), burst(room, size), "of $size at once")
            }
        }
        assertEquals(0, doubleBookings())
    }

    /** Somebody else has every table and does not finish, so a booking that is trying has to wait. */
    @Test
    fun `whoever only looks does not wait for those who book`() {
        val room = roomOf(10)
        val token = host(room)
        val day =
            ListReservationsRequest
                .newBuilder()
                .setRestaurantId(ReservationProtos.uuid(room.id))
                .setDate(ReservationProtos.date(room.date))
                .build()

        val booking = CoroutineScope(Dispatchers.IO)
        val booked =
            world.transactions.execute { held ->
                takeEveryTable(room)
                val all = booking.async { burst(room, 30) }
                while (waitingForATable() < 4) Thread.sleep(20)

                runBlocking { repeat(40) { client.listReservations(day, token) } }

                assertTrue(all.isActive, "the bookings were still waiting while we looked")
                held.setRollbackOnly()
                all
            }

        assertTrue(runBlocking { booked.await() } > 0)
    }

    private fun takeEveryTable(room: TestRestaurant) =
        world.jdbc
            .sql(
                """
                INSERT INTO table_occupancy (id, restaurant_id, table_unit_id, period, kind)
                SELECT gen_random_uuid(), :restaurant, unit, tstzrange(:from, :to, '[)'), 'BLOCK' FROM unnest(:units) unit
                """.trimIndent(),
            ).param("restaurant", room.id)
            .param("from", java.sql.Timestamp.from(room.seatingAt.minus(Duration.ofDays(1))))
            .param("to", java.sql.Timestamp.from(room.seatingAt.plus(Duration.ofDays(1))))
            .param("units", room.units.values.toTypedArray())
            .update()

    private fun waitingForATable(): Int =
        world.jdbc
            .sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'")
            .query(Int::class.java)
            .single()

    /** One wants the tables in this order and the other in that, so each would wait for the other. */
    @Test
    fun `two parties after the same two tables do not stand in each other's way`() {
        val both = Executors.newFixedThreadPool(2)
        repeat(30) {
            val room = world.restaurant()
            val tables = listOf(room.unit("T5"), room.unit("T6"))
            val outcomes = both.invokeAll(listOf(tables, tables.reversed()).map { named(room, it) }).map { it.get(30, TimeUnit.SECONDS) }

            assertEquals(listOf("BOOKED", "SLOT_TAKEN"), outcomes.sorted())
        }
        both.shutdown()
    }

    /** Here they do: each has what the other wants. PostgreSQL ends one of them, and we try again. */
    @Test
    fun `two hosts who swap the tables of two parties are both answered`() {
        val both = Executors.newFixedThreadPool(2)
        repeat(10) {
            val room = world.restaurant()
            val here = world.book(room, party = 4, units = listOf(room.unit("T5")), source = "PHONE")
            val there = world.book(room, party = 4, units = listOf(room.unit("T6")), source = "PHONE")
            val moves = listOf(here.id to room.unit("T6"), there.id to room.unit("T5"))
            val outcomes = both.invokeAll(moves.map { (id, to) -> moved(id, to) }).map { it.get(30, TimeUnit.SECONDS) }

            assertTrue(outcomes.all { it in setOf("MOVED", "SLOT_TAKEN") }, "$outcomes")
        }
        both.shutdown()
        assertEquals(0, doubleBookings())
    }

    private fun named(
        room: TestRestaurant,
        units: List<UUID>,
    ) = Callable { outcome("BOOKED") { world.book(room, party = 8, units = units, source = "PHONE") } }

    private fun moved(
        id: UUID,
        to: UUID,
    ) = Callable { outcome("MOVED") { world.lifecycle.assignTables(id, listOf(to)) } }

    private fun outcome(
        done: String,
        work: () -> Unit,
    ): String =
        try {
            work()
            done
        } catch (e: DomainError) {
            e.code
        } catch (e: Exception) {
            e.toString()
        }

    private fun doubleBookings(): Int =
        world.jdbc
            .sql(
                """
                SELECT count(*) FROM table_occupancy a JOIN table_occupancy b
                ON a.table_unit_id = b.table_unit_id AND a.id < b.id AND a.period && b.period
                WHERE a.state = 'ACTIVE' AND b.state = 'ACTIVE'
                """.trimIndent(),
            ).query(Int::class.java)
            .single()
}
