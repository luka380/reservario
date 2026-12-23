package com.reservario.restaurant

import com.reservario.contracts.restaurant.v1.RetireAreaRequest
import com.reservario.contracts.restaurant.v1.RetireTableRequest
import com.reservario.contracts.restaurant.v1.SetTableStatusRequest
import com.reservario.contracts.restaurant.v1.Table
import com.reservario.restaurant.RestaurantWorld.Companion.auth
import com.reservario.restaurant.RestaurantWorld.Companion.proto
import com.reservario.restaurant.RestaurantWorld.Companion.refusal
import com.reservario.restaurant.RestaurantWorld.House
import io.grpc.Status
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Rooms, tables and the combinations of them. */
class FloorPlanIT : RestaurantServiceIT() {
    @Test
    fun `a table cannot stand in another restaurant's room`() =
        runBlocking<Unit> {
            val mine = world.open()
            val theirRoom = world.area(world.open())

            assertEquals(Status.Code.INVALID_ARGUMENT, refusal { world.table(mine, "T1") { areaId = theirRoom.id } })
        }

    @Test
    fun `a room with tables in it is not retired, and another restaurant's cannot be`() =
        runBlocking<Unit> {
            val house = world.open()
            val room = world.area(house)
            val table = world.table(house, "T1") { areaId = room.id }
            val request =
                RetireAreaRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setId(room.id)
                    .build()
            val stranger = world.open()

            assertEquals(Status.Code.ALREADY_EXISTS, refusal { world.restaurants.retireArea(request, auth(house.token)) })
            assertEquals(
                Status.Code.NOT_FOUND,
                refusal {
                    world.restaurants.retireArea(request.toBuilder().setRestaurantId(stranger.proto).build(), auth(stranger.token))
                },
            )
            retireTable(house, table)
            world.restaurants.retireArea(request, auth(house.token))
            assertTrue(world.plan(house).areasList.isEmpty())
            assertTrue("area.retired" in eventsOf(house))
        }

    private suspend fun retireTable(
        house: House,
        table: Table,
    ) = world.restaurants.retireTable(
        RetireTableRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setTableId(table.id)
            .build(),
        auth(house.token),
    )

    @Test
    fun `a new table may take the label of a retired one`() =
        runBlocking<Unit> {
            val house = world.open()
            val old = world.table(house, "T5")
            assertEquals(Status.Code.ALREADY_EXISTS, refusal { world.table(house, "T5") })
            retireTable(house, old)

            val replacement = world.table(house, "T5", seats = 6)

            assertNotEquals(old.id, replacement.id)
            assertEquals(Status.Code.NOT_FOUND, refusal { world.table(house, "T5b") { id = old.id } })
        }

    @Test
    fun `changing how many a table seats changes what can be booked`() =
        runBlocking<Unit> {
            val house = world.open()
            val table = world.table(house, "T1", seats = 4)

            val larger = world.table(house, "T1", seats = 6) { id = table.id }

            assertEquals(listOf(6), larger.unitsList.filter { it.status == "ACTIVE" }.map { it.seats })
            assertEquals(table.unitsList.single().id, larger.unitsList.single().id, "bookings still point at the same unit")
        }

    @Test
    fun `retiring a table ends the combinations it was part of`() =
        runBlocking<Unit> {
            val house = world.open()
            val tables = listOf("T1", "T2", "T3").map { world.table(house, it) }
            val units = tables.map { it.unitsList.single().id }
            world.combination(house, "T1+T2", units.take(2))
            world.combination(house, "T2+T3", units.drop(1))

            retireTable(house, tables.first())

            assertEquals(listOf("T2+T3"), world.plan(house).combinationsList.map { it.label })
            assertTrue("combination.retired" in eventsOf(house))
        }

    @Test
    fun `a combination can be changed, but not through another restaurant`() =
        runBlocking<Unit> {
            val house = world.open()
            val units =
                listOf("T1", "T2", "T3").map {
                    world
                        .table(house, it)
                        .unitsList
                        .single()
                        .id
                }
            val first = world.combination(house, "T1+T2", units.take(2))
            val stranger = world.open()
            val theirs =
                listOf("A", "B").map {
                    world
                        .table(stranger, it)
                        .unitsList
                        .single()
                        .id
                }

            val changed = world.combination(house, "Velika", units, first.id)

            assertEquals(first.id, changed.id)
            assertEquals(
                3,
                world
                    .plan(house)
                    .combinationsList
                    .single()
                    .tableUnitIdsCount,
            )
            assertEquals(Status.Code.NOT_FOUND, refusal { world.combination(stranger, "Tuđa", theirs, first.id) })
        }

    @Test
    fun `a host may take a table out of use but not retire it`() =
        runBlocking<Unit> {
            val house = world.open()
            val table = world.table(house, "T1")
            val request =
                SetTableStatusRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setTableId(table.id)
                    .setReason("Klima noga")
            val host = auth(house.tokenFor("HOST"))

            assertEquals(
                "OUT_OF_SERVICE",
                world.restaurants.setTableStatus(request.setStatus("OUT_OF_SERVICE").build(), host).status,
            )
            assertEquals(
                Status.Code.INVALID_ARGUMENT,
                refusal { world.restaurants.setTableStatus(request.setStatus("RETIRED").build(), host) },
            )
        }
}
