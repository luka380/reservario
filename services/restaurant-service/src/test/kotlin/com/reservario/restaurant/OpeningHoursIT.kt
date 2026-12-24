package com.reservario.restaurant

import com.reservario.contracts.restaurant.v1.EditTodayRequest
import com.reservario.contracts.restaurant.v1.GetTurnTimesRequest
import com.reservario.contracts.restaurant.v1.OverrideBusinessDayRequest
import com.reservario.contracts.restaurant.v1.PreviewDaysRequest
import com.reservario.contracts.restaurant.v1.ResetBusinessDayRequest
import com.reservario.contracts.restaurant.v1.ServiceWindow
import com.reservario.contracts.restaurant.v1.SetTurnTimesRequest
import com.reservario.contracts.restaurant.v1.TableException
import com.reservario.contracts.restaurant.v1.TurnTimeBand
import com.reservario.contracts.restaurant.v1.UpsertPlanRequest
import com.reservario.contracts.restaurant.v1.UpsertRuleRequest
import com.reservario.platform.grpc.GrpcErrorMapping
import com.reservario.restaurant.RestaurantWorld.Companion.auth
import com.reservario.restaurant.RestaurantWorld.Companion.proto
import com.reservario.restaurant.RestaurantWorld.Companion.refusal
import com.reservario.restaurant.RestaurantWorld.Companion.today
import com.reservario.restaurant.RestaurantWorld.House
import com.reservario.restaurant.domain.DayStatus
import com.reservario.restaurant.domain.ResolvedWindow
import com.reservario.restaurant.domain.SlotMode
import com.reservario.restaurant.infrastructure.BusinessDayRepository
import com.reservario.restaurant.infrastructure.DaySource
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** When a restaurant is open: rules, what a change to them would do, and days a person decided on. */
class OpeningHoursIT : RestaurantServiceIT() {
    @Autowired private lateinit var businessDays: BusinessDayRepository

    private fun previewOf(
        house: House,
        change: PreviewDaysRequest.Builder.() -> Unit = {},
    ) = runBlocking {
        world.schedules.previewDays(
            PreviewDaysRequest
                .newBuilder()
                .setRestaurantId(house.proto)
                .setDays(5)
                .apply(change)
                .build(),
            auth(house.token),
        )
    }

    @Test
    fun `a change to the rules can be tried before it is saved`() =
        runBlocking<Unit> {
            val house = world.open()
            val rule = world.openEveryEvening(house)

            val asItIs = previewOf(house)
            val withoutIt = previewOf(house) { deletedRuleId = rule.id }
            val shorter =
                previewOf(house) {
                    setRule(
                        world
                            .everyEvening(house, rule.planId)
                            .toBuilder()
                            .setId(rule.id)
                            .setWindows(0, world.evening(closes = "22:00")),
                    )
                }
            val archived =
                previewOf(house) {
                    // Without the restaurant, as the page sends it: the preview says which one it is.
                    plan =
                        UpsertPlanRequest
                            .newBuilder()
                            .setId(rule.planId)
                            .setName("Redovni raspored")
                            .setStatus("ARCHIVED")
                            .build()
                }

            assertEquals(0, asItIs.changedCount)
            assertEquals(5, withoutIt.changedCount)
            assertTrue(withoutIt.daysList.all { it.status == "CLOSED" && it.currentStatus == "OPEN" })
            assertEquals(5, shorter.changedCount)
            assertEquals(5, archived.changedCount)
            assertEquals(0, previewOf(house).changedCount, "nothing was saved by asking")
        }

    @Test
    fun `an overridden day can be given back to the rules`() =
        runBlocking<Unit> {
            val house = world.open()
            world.openEveryEvening(house)
            val date = today().plusDays(2)
            val override =
                OverrideBusinessDayRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setDate(proto(date))
                    .setStatus("CLOSED")
                    .setNote("Privatna proslava")
                    .build()
            val reset =
                ResetBusinessDayRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setDate(proto(date))
                    .build()
            world.schedules.overrideBusinessDay(override, auth(house.token))
            world.materialize(house)
            assertEquals("CLOSED", world.day(house, date).status)

            val back = world.schedules.resetBusinessDay(reset, auth(house.token))

            assertEquals("OPEN", back.status)
            assertEquals("MATERIALIZED", back.source)
            assertEquals("", back.note)
            val host = auth(house.tokenFor("HOST"))
            assertEquals(Status.Code.PERMISSION_DENIED, refusal { world.schedules.resetBusinessDay(reset, host) })
        }

    @Test
    fun `a host who tries to change tomorrow is told that only today is theirs`() =
        runBlocking<Unit> {
            val house = world.open()
            world.openEveryEvening(house)
            val request =
                OverrideBusinessDayRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setDate(proto(today().plusDays(1)))
                    .setStatus("CLOSED")
                    .build()

            val failure =
                assertFailsWith<StatusException> {
                    world.schedules.overrideBusinessDay(request, auth(house.tokenFor("HOST")))
                }

            assertEquals("NOT_TODAY", failure.trailers?.get(GrpcErrorMapping.CODE_KEY))
        }

    @Test
    fun `an open day needs a service, and every service needs to make sense`() =
        runBlocking<Unit> {
            val house = world.open()
            val override =
                OverrideBusinessDayRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setDate(proto(today().plusDays(1)))
                    .setStatus("OPEN")
            val theirRoom = world.area(world.open())

            fun refused(window: ServiceWindow?) =
                refusal {
                    world.schedules.overrideBusinessDay(
                        override
                            .clone()
                            .apply { window?.let(::addWindows) }
                            .build(),
                        auth(house.token),
                    )
                }

            assertEquals(Status.Code.INVALID_ARGUMENT, refused(null))
            assertEquals(Status.Code.INVALID_ARGUMENT, refused(world.evening(opens = "23:00", closes = "18:00")))
            assertEquals(
                Status.Code.INVALID_ARGUMENT,
                refused(
                    world
                        .evening()
                        .toBuilder()
                        .addAreaIds(theirRoom.id)
                        .build(),
                ),
            )
        }

    @Test
    fun `after midnight today is still the evening that is going on`() =
        runBlocking<Unit> {
            val house = world.open()
            world.openEveryEvening(house)
            val yesterday = today().minusDays(1)
            val now = Instant.now()
            val lateService =
                ResolvedWindow(
                    name = "Večera",
                    opensAt = now.minusSeconds(6 * 3600),
                    closesAt = now.plusSeconds(3600),
                    lastSeatingAt = now.plusSeconds(1800),
                    slotMode = SlotMode.FIXED,
                    slotIntervalMinutes = 30,
                    maxCoversPerInterval = null,
                    displayOrder = 0,
                    areaIds = emptyList(),
                )
            businessDays.saveHumanEdit(
                house.id,
                yesterday,
                DaySource.OVERRIDE,
                DayStatus.OPEN,
                null,
                listOf(lateService),
                house.ownerId,
            )

            val closed =
                world.schedules.editToday(
                    EditTodayRequest
                        .newBuilder()
                        .setRestaurantId(house.proto)
                        .setStatus("CLOSED")
                        .build(),
                    auth(house.token),
                )

            assertEquals(proto(yesterday), closed.date)
        }

    @Test
    fun `a table closed for today can be opened again and the note survives`() =
        runBlocking<Unit> {
            val house = world.open()
            world.openEveryEvening(house)
            val table = world.table(house, "T1")
            val edit = EditTodayRequest.newBuilder().setRestaurantId(house.proto)
            val host = auth(house.tokenFor("HOST"))

            world.schedules.editToday(
                edit
                    .clone()
                    .setNote("Sto T1 na popravci")
                    .addExceptions(TableException.newBuilder().setTableId(table.id).setKind("CLOSED"))
                    .build(),
                host,
            )
            val reopened = world.schedules.editToday(edit.clone().addClearedTableIds(table.id).build(), host)

            assertTrue(reopened.exceptionsList.isEmpty())
            assertEquals("Sto T1 na popravci", reopened.note)
            assertEquals(1, reopened.windowsCount, "and the evening is as long as it was")

            val theirs = world.table(world.open(), "T1")
            assertEquals(
                Status.Code.INVALID_ARGUMENT,
                refusal {
                    world.schedules.editToday(
                        edit.clone().addExceptions(TableException.newBuilder().setTableId(theirs.id)).build(),
                        host,
                    )
                },
            )
        }

    @Test
    fun `turn times can be read back and may not overlap`() =
        runBlocking<Unit> {
            val house = world.open()

            fun band(
                from: Int,
                to: Int,
                minutes: Int,
            ) = TurnTimeBand
                .newBuilder()
                .setMinParty(from)
                .setMaxParty(to)
                .setMinutes(minutes)
                .build()

            suspend fun save(vararg bands: TurnTimeBand) =
                world.schedules.setTurnTimes(
                    SetTurnTimesRequest
                        .newBuilder()
                        .setRestaurantId(house.proto)
                        .addAllBands(bands.toList())
                        .build(),
                    auth(house.token),
                )
            save(band(1, 2, 90), band(3, 6, 120))

            val read =
                world.schedules.getTurnTimes(
                    GetTurnTimesRequest.newBuilder().setRestaurantId(house.proto).build(),
                    auth(house.token),
                )

            assertEquals(listOf(90, 120), read.bandsList.map { it.minutes })
            assertEquals(Status.Code.INVALID_ARGUMENT, refusal { save(band(1, 4, 90), band(4, 6, 120)) })
            assertEquals(Status.Code.INVALID_ARGUMENT, refusal { save(band(1, 4, 5)) })
        }

    @Test
    fun `a rule for some rooms is noticed when only the rooms change`() =
        runBlocking<Unit> {
            val house = world.open()
            val room = world.area(house, "Sala")
            val rule = world.openEveryEvening(house, days = 3)
            world.schedules.upsertRule(
                world
                    .everyEvening(house, rule.planId, listOf(room.id))
                    .toBuilder()
                    .setId(rule.id)
                    .build(),
                auth(house.token),
            )

            val result = world.materialize(house, days = 3)

            assertEquals(3, result.updated)
        }

    @Test
    fun `a holiday beats the working week and says why`() =
        runBlocking<Unit> {
            val house = world.open()
            val everyEvening = world.openEveryEvening(house, days = 3)
            val holiday = today().plusDays(1)
            world.schedules.upsertRule(
                UpsertRuleRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setPlanId(everyEvening.planId)
                    .setRecurrence("DATE")
                    .setSpecificDate(proto(holiday))
                    .setIsClosed(true)
                    .setNote("Renoviranje")
                    .build(),
                auth(house.token),
            )

            val result = world.materialize(house, days = 3)

            assertEquals(1, result.updated)
            val day = businessDays.require(house.id, holiday)
            assertEquals(DayStatus.CLOSED to "Renoviranje", day.status to day.note)
            assertEquals(0, world.materialize(house, days = 3).updated, "nothing changed since")
        }
}
