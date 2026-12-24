package com.reservario.restaurant

import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.identity.v1.ProfileChanged
import com.reservario.contracts.restaurant.v1.ListStaffRequest
import com.reservario.contracts.restaurant.v1.Restaurant
import com.reservario.contracts.restaurant.v1.UpdateRestaurantRequest
import com.reservario.platform.core.id.Uuid7
import com.reservario.restaurant.RestaurantWorld.Companion.auth
import com.reservario.restaurant.RestaurantWorld.Companion.proto
import com.reservario.restaurant.RestaurantWorld.Companion.refusal
import com.reservario.restaurant.RestaurantWorld.Companion.today
import com.reservario.restaurant.RestaurantWorld.House
import com.reservario.restaurant.infrastructure.ProfileConsumer
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import com.google.protobuf.Any as ProtoAny

/** A restaurant closes for good when the last guest has paid and gone, and not before. */
class ClosingForGoodIT : RestaurantServiceIT() {
    @Autowired private lateinit var profiles: ProfileConsumer

    private suspend fun close(
        house: House,
        version: Int = 0,
    ): Restaurant =
        world.restaurants.updateRestaurant(
            UpdateRestaurantRequest
                .newBuilder()
                .setId(house.proto)
                .setStatus("RETIRED")
                .setExpectedVersion(version)
                .build(),
            auth(house.token),
        )

    private fun asked(house: House) = Neighbours.askedAbout(house.id).map { it.what }

    @Test
    fun `it says which tables are still open, and stays open itself`() =
        runBlocking<Unit> {
            val house = world.open()
            Neighbours.occupied[house.id] = listOf("T5", "T1")
            Neighbours.unpaid[house.id] = listOf("T5", "T9")

            val refused = assertFailsWith<StatusException> { close(house) }

            assertEquals("Pre zatvaranja naplatite račune i oslobodite stolove: T1, T5, T9", refused.status.description)
            assertEquals(Status.Code.OK, refusal { world.area(house) })
        }

    @Test
    fun `a bill left behind by guests who have gone keeps it open, and people can sit down again`() =
        runBlocking<Unit> {
            val house = world.open()
            Neighbours.unpaid[house.id] = listOf("T9")

            assertEquals(Status.Code.ALREADY_EXISTS, refusal { close(house) })
            assertEquals(listOf("stop", "bills", "resume"), asked(house))

            Neighbours.unpaid.remove(house.id)
            assertEquals("RETIRED", close(house).status)
            assertEquals(listOf("stop", "bills"), asked(house).drop(3))
            assertEquals(setOf<String?>(house.token), Neighbours.askedAbout(house.id).map { it.token }.toSet())
        }

    @Test
    fun `nobody closes what they cannot ask about, or have not seen`() =
        runBlocking<Unit> {
            val house = world.open()
            Neighbours.tillDown += house.id
            assertEquals(Status.Code.UNAVAILABLE, refusal { close(house) })

            Neighbours.tillDown -= house.id
            assertEquals(Status.Code.ABORTED, refusal { close(house, version = 7) })
            assertEquals("resume", asked(house).last())
            assertEquals(Status.Code.PERMISSION_DENIED, refusal { close(house.copy(token = house.tokenFor("MANAGER"))) })
        }

    @Test
    fun `nothing is added to a closed restaurant`() =
        runBlocking<Unit> {
            val house = world.open()
            val marko = world.hire(house)
            world.table(house, "T1")
            close(house)

            val refusals =
                listOf(
                    refusal { world.area(house, "Bašta") },
                    refusal { world.table(house, "T2") },
                    refusal { world.openEveryEvening(house) },
                    refusal { world.shift(house, marko.id, today().plusDays(1)) },
                )
            assertEquals(refusals.map { Status.Code.ALREADY_EXISTS }, refusals)
            assertEquals(1, world.plan(house).tablesCount, "and what there was can still be read")
        }

    @Test
    fun `somebody who changes their name has the new one on every staff list`() =
        runBlocking<Unit> {
            val jelena = UUID.randomUUID()
            val houses = List(2) { world.open() }.onEach { world.hire(it, "Jelena Ilić", jelena) }
            world.hire(houses.first(), "Marko Petrović")
            val changed =
                EventEnvelope
                    .newBuilder()
                    .setEventId(proto(Uuid7.generate()))
                    .setEventType("profile.changed")
                    .setPayload(
                        ProtoAny.pack(
                            ProfileChanged
                                .newBuilder()
                                .setUserId(proto(jelena))
                                .setDisplayName("Jelena Kostić")
                                .build(),
                        ),
                    ).build()

            profiles.handle(changed)
            assertEquals(listOf(listOf("Jelena Kostić", "Marko Petrović"), listOf("Jelena Kostić")), houses.map { namesAt(it) })

            houses.forEach { world.hire(it, "Jelena K.", jelena) }
            profiles.handle(changed)
            assertEquals(listOf("Jelena K."), namesAt(houses.last()), "told twice, it happens once")
        }

    private suspend fun namesAt(house: House): List<String> =
        world.staff
            .listStaff(ListStaffRequest.newBuilder().setRestaurantId(house.proto).build(), auth(house.token))
            .staffList
            .map { it.displayName }
            .sorted()
}
