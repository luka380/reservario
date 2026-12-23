package com.reservario.restaurant

import com.reservario.contracts.restaurant.v1.AssignServerRequest
import com.reservario.contracts.restaurant.v1.CancelShiftRequest
import com.reservario.contracts.restaurant.v1.DeactivateStaffRequest
import com.reservario.contracts.restaurant.v1.ListMyShiftsRequest
import com.reservario.contracts.restaurant.v1.PublishShiftsRequest
import com.reservario.contracts.restaurant.v1.RemoveAssignmentRequest
import com.reservario.contracts.restaurant.v1.Shift
import com.reservario.contracts.restaurant.v1.UpsertSectionRequest
import com.reservario.restaurant.RestaurantWorld.Companion.auth
import com.reservario.restaurant.RestaurantWorld.Companion.proto
import com.reservario.restaurant.RestaurantWorld.Companion.refusal
import com.reservario.restaurant.RestaurantWorld.Companion.today
import io.grpc.Status
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Who works here, when, and what they look after. */
class RosterIT : RestaurantServiceIT() {
    @Test
    fun `somebody who leaves loses their coming shifts and can come back`() =
        runBlocking<Unit> {
            val house = world.open()
            val userId = UUID.randomUUID()
            val marko = world.hire(house, userId = userId)
            val tomorrow = today().plusDays(1)
            world.shift(house, marko.id, tomorrow)
            val leave =
                DeactivateStaffRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setId(marko.id)
                    .build()

            world.staff.deactivateStaff(leave, auth(house.token))

            assertEquals(listOf("CANCELLED"), world.roster(house, tomorrow).shiftsList.map { it.status })
            assertTrue(eventsOf(house).containsAll(listOf("staff.deactivated", "shift.cancelled")))
            assertEquals(Status.Code.ALREADY_EXISTS, refusal { world.shift(house, marko.id, tomorrow) })

            val again = world.hire(house, name = "Marko P.", userId = userId)
            assertEquals(marko.id, again.id, "the row his old shifts name")
            assertEquals("ACTIVE", again.status)
            assertEquals("PLANNED", world.shift(house, marko.id, tomorrow).status)
        }

    @Test
    fun `cancelling a shift frees what it covered`() =
        runBlocking<Unit> {
            val house = world.open()
            val table = world.table(house, "T1")
            val date = today().plusDays(1)
            val first = world.shift(house, world.hire(house, "Marko").id, date)
            val second = world.shift(house, world.hire(house, "Jelena").id, date)

            suspend fun cover(shift: Shift) =
                world.staff.assignServer(
                    AssignServerRequest
                        .newBuilder()
                        .setRestaurantId(house.proto)
                        .setShiftId(shift.id)
                        .setScopeType("TABLE")
                        .setScopeId(table.id)
                        .setFrom(shift.startsAt)
                        .setTo(shift.endsAt)
                        .build(),
                    auth(house.token),
                )
            cover(first)
            assertEquals(Status.Code.ALREADY_EXISTS, refusal { cover(second) })

            world.staff.cancelShift(
                CancelShiftRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setShiftId(first.id)
                    .build(),
                auth(house.token),
            )
            val assignment = cover(second)
            assertEquals(listOf(assignment.id), world.roster(house, date).assignmentsList.map { it.id })

            val remove =
                RemoveAssignmentRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setId(assignment.id)
                    .build()
            world.staff.removeAssignment(remove, auth(house.token))
            assertTrue(world.roster(house, date).assignmentsList.isEmpty())
            assertEquals(Status.Code.NOT_FOUND, refusal { world.staff.removeAssignment(remove, auth(house.token)) })
        }

    @Test
    fun `nobody is given another restaurant's table, person or section`() =
        runBlocking<Unit> {
            val house = world.open()
            val stranger = world.open()
            val theirTable = world.table(stranger, "T1")
            val shift = world.shift(house, world.hire(house).id, today().plusDays(1))
            val theirWaiter = world.hire(stranger)

            assertEquals(
                Status.Code.INVALID_ARGUMENT,
                refusal {
                    world.staff.assignServer(
                        AssignServerRequest
                            .newBuilder()
                            .setRestaurantId(house.proto)
                            .setShiftId(shift.id)
                            .setScopeType("TABLE")
                            .setScopeId(theirTable.id)
                            .setFrom(shift.startsAt)
                            .setTo(shift.endsAt)
                            .build(),
                        auth(house.token),
                    )
                },
            )
            assertEquals(
                Status.Code.INVALID_ARGUMENT,
                refusal {
                    world.staff.upsertSection(
                        UpsertSectionRequest
                            .newBuilder()
                            .setRestaurantId(house.proto)
                            .setName("Leva strana")
                            .addTableIds(theirTable.id)
                            .build(),
                        auth(house.token),
                    )
                },
            )
            assertEquals(Status.Code.NOT_FOUND, refusal { world.shift(house, theirWaiter.id, today().plusDays(1)) })
            assertEquals(
                Status.Code.NOT_FOUND,
                refusal {
                    world.staff.deactivateStaff(
                        DeactivateStaffRequest
                            .newBuilder()
                            .setRestaurantId(house.proto)
                            .setId(theirWaiter.id)
                            .build(),
                        auth(house.token),
                    )
                },
            )
        }

    @Test
    fun `a waiter sees their own shifts once they are published`() =
        runBlocking<Unit> {
            val house = world.open()
            val userId = UUID.randomUUID()
            val date = today().plusDays(1)
            world.shift(house, world.hire(house, "Marko", userId).id, date)
            world.shift(house, world.hire(house, "Jelena").id, date)

            suspend fun mine() =
                world.staff
                    .listMyShifts(
                        ListMyShiftsRequest
                            .newBuilder()
                            .setRestaurantId(house.proto)
                            .setFrom(proto(today()))
                            .setTo(proto(today().plusDays(7)))
                            .build(),
                        auth(house.tokenFor("SERVER", userId)),
                    ).shiftsList

            assertTrue(mine().isEmpty(), "a plan may still change")
            val publish =
                PublishShiftsRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setBusinessDate(proto(date))
                    .build()
            world.staff.publishShifts(publish, auth(house.token))
            world.staff.publishShifts(publish, auth(house.token))

            assertEquals(listOf("Marko"), mine().map { it.staffDisplayName })
            assertEquals(1, eventsOf(house).count { it == "shift.published" }, "publishing again tells nobody anything new")
        }
}
