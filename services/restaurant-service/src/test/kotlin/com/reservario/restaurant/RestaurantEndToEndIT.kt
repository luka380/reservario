package com.reservario.restaurant

import com.reservario.contracts.common.v1.BusinessDate
import com.reservario.contracts.restaurant.v1.CreateRestaurantRequest
import com.reservario.contracts.restaurant.v1.DefineCombinationRequest
import com.reservario.contracts.restaurant.v1.EditTodayRequest
import com.reservario.contracts.restaurant.v1.FloorPlanRequest
import com.reservario.contracts.restaurant.v1.GetBusinessDayRequest
import com.reservario.contracts.restaurant.v1.ListBusinessDaysRequest
import com.reservario.contracts.restaurant.v1.ListPlansRequest
import com.reservario.contracts.restaurant.v1.MaterializeRequest
import com.reservario.contracts.restaurant.v1.OverrideBusinessDayRequest
import com.reservario.contracts.restaurant.v1.PreviewDaysRequest
import com.reservario.contracts.restaurant.v1.RestaurantServiceGrpcKt
import com.reservario.contracts.restaurant.v1.ScheduleServiceGrpcKt
import com.reservario.contracts.restaurant.v1.ServiceWindow
import com.reservario.contracts.restaurant.v1.SplitTableRequest
import com.reservario.contracts.restaurant.v1.TableException
import com.reservario.contracts.restaurant.v1.UnitSpec
import com.reservario.contracts.restaurant.v1.UpsertAreaRequest
import com.reservario.contracts.restaurant.v1.UpsertPlanRequest
import com.reservario.contracts.restaurant.v1.UpsertRuleRequest
import com.reservario.contracts.restaurant.v1.UpsertTableRequest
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
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestIdentityConfiguration::class)
class RestaurantEndToEndIT {
    @Autowired private lateinit var grpcServer: GrpcServerRunner

    @Autowired private lateinit var jdbc: JdbcClient

    private val channel: ManagedChannel by lazy {
        ManagedChannelBuilder.forAddress("localhost", grpcServer.boundPort).usePlaintext().build()
    }

    private fun restaurants() = RestaurantServiceGrpcKt.RestaurantServiceCoroutineStub(channel)

    private fun schedules() = ScheduleServiceGrpcKt.ScheduleServiceCoroutineStub(channel)

    private fun auth(token: String) = Metadata().apply { put(CallContext.AUTH_HEADER, "Bearer $token") }

    private fun protoUuid(id: UUID) = ProtoUuid.newBuilder().setValue(id.toString()).build()

    private fun protoDate(date: LocalDate) =
        BusinessDate
            .newBuilder()
            .setYear(date.year)
            .setMonth(date.monthValue)
            .setDay(date.dayOfMonth)
            .build()

    private fun today() = LocalDate.now(ZoneId.of("Europe/Belgrade"))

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

    private fun addTable(
        restaurantId: UUID,
        token: String,
        label: String,
        seats: Int,
        divisible: Boolean = false,
    ) = runBlocking {
        restaurants().upsertTable(
            UpsertTableRequest
                .newBuilder()
                .setRestaurantId(protoUuid(restaurantId))
                .setLabel(label)
                .setSeatsMin(1)
                .setSeatsMax(seats)
                .setDivisible(divisible)
                .setCombinable(true)
                .build(),
            auth(token),
        )
    }

    // ---- floor plan --------------------------------------------------------

    @Test
    fun `creating a restaurant returns it with its timezone`() {
        val (id, _) = newRestaurant()

        val fetched =
            runBlocking {
                restaurants().getRestaurant(
                    com.reservario.contracts.restaurant.v1.GetRestaurantRequest
                        .newBuilder()
                        .setId(protoUuid(id))
                        .build(),
                )
            }

        assertEquals("Europe/Belgrade", fetched.timezone)
        assertEquals("RSD", fetched.currency)
    }

    @Test
    fun `a new table has exactly one unit covering the whole of it`() {
        val (id, token) = newRestaurant()

        val table = addTable(id, token, "T12", seats = 4)

        assertEquals(1, table.unitsCount)
        assertEquals("whole", table.getUnits(0).label)
        assertEquals(4, table.getUnits(0).seats)
    }

    @Test
    fun `splitting a divisible table conserves its seats`() {
        val (id, token) = newRestaurant()
        val table = addTable(id, token, "T20", seats = 12, divisible = true)

        val split =
            runBlocking {
                restaurants().splitTable(
                    SplitTableRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setTableId(table.id)
                        .addUnits(
                            UnitSpec
                                .newBuilder()
                                .setLabel("A")
                                .setSeats(6)
                                .build(),
                        ).addUnits(
                            UnitSpec
                                .newBuilder()
                                .setLabel("B")
                                .setSeats(6)
                                .build(),
                        ).build(),
                    auth(token),
                )
            }

        assertEquals(2, split.unitsCount)
        assertEquals(12, split.unitsList.sumOf { it.seats })
        assertEquals(setOf("A", "B"), split.unitsList.map { it.label }.toSet())
    }

    @Test
    fun `a split whose parts do not sum to the table's capacity is refused`() {
        val (id, token) = newRestaurant()
        val table = addTable(id, token, "T21", seats = 12, divisible = true)

        val failure =
            assertFailsWith<StatusException> {
                runBlocking {
                    restaurants().splitTable(
                        SplitTableRequest
                            .newBuilder()
                            .setRestaurantId(protoUuid(id))
                            .setTableId(table.id)
                            .addUnits(
                                UnitSpec
                                    .newBuilder()
                                    .setLabel("A")
                                    .setSeats(6)
                                    .build(),
                            ).addUnits(
                                UnitSpec
                                    .newBuilder()
                                    .setLabel("B")
                                    .setSeats(4)
                                    .build(),
                            ).build(),
                        auth(token),
                    )
                }
            }

        // Letting this through would quietly change the restaurant's capacity.
        assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
    }

    @Test
    fun `a table that is not divisible cannot be split`() {
        val (id, token) = newRestaurant()
        val table = addTable(id, token, "T22", seats = 4, divisible = false)

        val failure =
            assertFailsWith<StatusException> {
                runBlocking {
                    restaurants().splitTable(
                        SplitTableRequest
                            .newBuilder()
                            .setRestaurantId(protoUuid(id))
                            .setTableId(table.id)
                            .addUnits(
                                UnitSpec
                                    .newBuilder()
                                    .setLabel("A")
                                    .setSeats(2)
                                    .build(),
                            ).addUnits(
                                UnitSpec
                                    .newBuilder()
                                    .setLabel("B")
                                    .setSeats(2)
                                    .build(),
                            ).build(),
                        auth(token),
                    )
                }
            }

        assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
    }

    @Test
    fun `a combination may seat more than the sum of its tables`() {
        val (id, token) = newRestaurant()
        val t5 = addTable(id, token, "T5", seats = 4)
        val t6 = addTable(id, token, "T6", seats = 4)

        val combination =
            runBlocking {
                restaurants().defineCombination(
                    DefineCombinationRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setLabel("T5+T6")
                        .addTableUnitIds(t5.getUnits(0).id)
                        .addTableUnitIds(t6.getUnits(0).id)
                        .setSeatsMin(5)
                        .setSeatsMax(10)
                        .build(),
                    auth(token),
                )
            }

        assertEquals(10, combination.seatsMax, "two four-tops pushed together seat ten, not eight")
        assertEquals(2, combination.tableUnitIdsCount)
    }

    @Test
    fun `a retired table disappears from the floor plan but is never deleted`() {
        val (id, token) = newRestaurant()
        val table = addTable(id, token, "T99", seats = 2)

        runBlocking {
            restaurants().retireTable(
                com.reservario.contracts.restaurant.v1.RetireTableRequest
                    .newBuilder()
                    .setRestaurantId(protoUuid(id))
                    .setTableId(table.id)
                    .build(),
                auth(token),
            )
        }

        val live = runBlocking { restaurants().getFloorPlan(FloorPlanRequest.newBuilder().setRestaurantId(protoUuid(id)).build()) }
        val all =
            runBlocking {
                restaurants().getFloorPlan(
                    FloorPlanRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setIncludeRetired(true)
                        .build(),
                )
            }

        assertTrue(live.tablesList.none { it.label == "T99" })
        assertTrue(all.tablesList.any { it.label == "T99" }, "history must still be able to name this table")
    }

    @Test
    fun `a server cannot edit the floor plan`() {
        val (id, _) = newRestaurant()
        val serverToken = TestIdentity.token(scopes = listOf(id to listOf("SERVER")))

        val failure =
            assertFailsWith<StatusException> {
                runBlocking {
                    restaurants().upsertArea(
                        UpsertAreaRequest
                            .newBuilder()
                            .setRestaurantId(protoUuid(id))
                            .setName("Bašta")
                            .build(),
                        auth(serverToken),
                    )
                }
            }

        assertEquals(Status.Code.PERMISSION_DENIED, failure.status.code)
    }

    // ---- schedule ----------------------------------------------------------

    private fun dinnerWindow(
        opens: String = "18:00",
        closes: String = "23:00",
    ) = ServiceWindow
        .newBuilder()
        .setName("Večera")
        .setOpensAt(opens)
        .setClosesAt(closes)
        .setSlotMode("FIXED")
        .setSlotIntervalMinutes(30)
        .setLastSeatingMinutesBeforeClose(60)
        .build()

    /** A restaurant open Monday to Saturday for dinner, closed on Sunday. */
    private fun weeklySchedule(
        restaurantId: UUID,
        token: String,
    ): UUID {
        val plan =
            runBlocking {
                schedules().upsertPlan(
                    UpsertPlanRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(restaurantId))
                        .setName("Redovni raspored")
                        .setPriority(0)
                        .build(),
                    auth(token),
                )
            }
        runBlocking {
            schedules().upsertRule(
                UpsertRuleRequest
                    .newBuilder()
                    .setRestaurantId(protoUuid(restaurantId))
                    .setPlanId(plan.id)
                    .setRecurrence("WEEKLY")
                    .setWeekdayMask(0b0111111) // Monday–Saturday
                    .addWindows(dinnerWindow())
                    .build(),
                auth(token),
            )
        }
        return UUID.fromString(plan.id.value)
    }

    private fun materialize(
        restaurantId: UUID,
        token: String,
        days: Int = 14,
    ) = runBlocking {
        schedules().materialize(
            MaterializeRequest
                .newBuilder()
                .setRestaurantId(protoUuid(restaurantId))
                .setDays(days)
                .build(),
            auth(token),
        )
    }

    /**
     * A plan a manager just created, before it has any rules.
     *
     * This listed nothing at all for a while: the query derived plans from a join through
     * their rules, so a fresh plan was invisible. A manager created one, saw an empty list,
     * created it again, and met a unique constraint reported as a 500.
     */
    @Test
    fun `a plan with no rules yet is still listed`() {
        val (id, token) = newRestaurant()
        val created =
            runBlocking {
                schedules().upsertPlan(
                    UpsertPlanRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setName("Letnji raspored")
                        .setPriority(5)
                        .build(),
                    auth(token),
                )
            }

        val listed =
            runBlocking {
                schedules().listPlans(
                    ListPlansRequest.newBuilder().setRestaurantId(protoUuid(id)).build(),
                    auth(token),
                )
            }

        assertEquals(1, listed.plansCount)
        assertEquals(created.id.value, listed.getPlans(0).id.value)
        assertEquals("Letnji raspored", listed.getPlans(0).name)
        assertEquals(0, listed.getPlans(0).rulesCount)
    }

    @Test
    fun `a listed plan carries its rules and their service windows`() {
        val (id, token) = newRestaurant()
        weeklySchedule(id, token)

        val listed =
            runBlocking {
                schedules().listPlans(
                    ListPlansRequest.newBuilder().setRestaurantId(protoUuid(id)).build(),
                    auth(token),
                )
            }

        val plan = listed.getPlans(0)
        assertEquals(1, plan.rulesCount)
        assertEquals("WEEKLY", plan.getRules(0).recurrence)
        assertEquals(0b0111111, plan.getRules(0).weekdayMask)
        // Wall clock, as it was typed — not an instant, which belongs to a resolved day.
        assertEquals("18:00", plan.getRules(0).getWindows(0).opensAt)
    }

    @Test
    fun `a weekly rule materialises open weekdays and closed Sundays`() {
        val (id, token) = newRestaurant()
        weeklySchedule(id, token)

        materialize(id, token, days = 14)

        val days =
            runBlocking {
                schedules().listBusinessDays(
                    ListBusinessDaysRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setFrom(protoDate(today()))
                        .setTo(protoDate(today().plusDays(13)))
                        .build(),
                    auth(token),
                )
            }

        assertEquals(14, days.daysCount)
        val sundays =
            days.daysList.filter {
                LocalDate.of(it.date.year, it.date.month, it.date.day).dayOfWeek.value == 7
            }
        assertTrue(sundays.isNotEmpty())
        assertTrue(sundays.all { it.status == "CLOSED" }, "Sunday is not in the weekday mask")
        assertTrue(days.daysList.filterNot { it in sundays }.all { it.status == "OPEN" })
    }

    @Test
    fun `materialising twice changes nothing the second time`() {
        val (id, token) = newRestaurant()
        weeklySchedule(id, token)

        val first = materialize(id, token, days = 7)
        val second = materialize(id, token, days = 7)

        assertEquals(7, first.created)
        assertEquals(0, second.created)
        assertEquals(0, second.updated)
    }

    @Test
    fun `a special date beats the weekly pattern`() {
        val (id, token) = newRestaurant()
        val plan = weeklySchedule(id, token)
        val specialDay = today().plusDays(3)

        runBlocking {
            schedules().upsertRule(
                UpsertRuleRequest
                    .newBuilder()
                    .setRestaurantId(protoUuid(id))
                    .setPlanId(protoUuid(plan))
                    .setRecurrence("DATE")
                    .setSpecificDate(protoDate(specialDay))
                    .setNote("Nova godina")
                    .addWindows(dinnerWindow(opens = "20:00", closes = "02:00").toBuilder().setCrossesMidnight(true).build())
                    .build(),
                auth(token),
            )
        }
        materialize(id, token, days = 7)

        val day =
            runBlocking {
                schedules().getBusinessDay(
                    GetBusinessDayRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setDate(protoDate(specialDay))
                        .build(),
                    auth(token),
                )
            }

        assertEquals("OPEN", day.status)
        val window = day.windowsList.single()
        // 20:00 to 02:00 the following morning: six hours, crossing midnight.
        assertEquals(6 * 3600L, window.closesAt.seconds - window.opensAt.seconds)
    }

    @Test
    fun `a manager override survives re-materialisation`() {
        val (id, token) = newRestaurant()
        weeklySchedule(id, token)
        materialize(id, token, days = 7)
        val closedDate = today().plusDays(2)

        runBlocking {
            schedules().overrideBusinessDay(
                OverrideBusinessDayRequest
                    .newBuilder()
                    .setRestaurantId(protoUuid(id))
                    .setDate(protoDate(closedDate))
                    .setStatus("CLOSED")
                    .setNote("Privatna zabava")
                    .build(),
                auth(token),
            )
        }
        val result = materialize(id, token, days = 7)

        val day =
            runBlocking {
                schedules().getBusinessDay(
                    GetBusinessDayRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setDate(protoDate(closedDate))
                        .build(),
                    auth(token),
                )
            }
        assertEquals("CLOSED", day.status)
        assertEquals("OVERRIDE", day.source)
        assertEquals("Privatna zabava", day.note)
        assertTrue(result.skippedHumanEdits >= 1, "materialisation must report what it left alone")
    }

    @Test
    fun `a manager cannot override a date in the past`() {
        val (id, token) = newRestaurant()

        val failure =
            assertFailsWith<StatusException> {
                runBlocking {
                    schedules().overrideBusinessDay(
                        OverrideBusinessDayRequest
                            .newBuilder()
                            .setRestaurantId(protoUuid(id))
                            .setDate(protoDate(today().minusDays(1)))
                            .setStatus("CLOSED")
                            .build(),
                        auth(token),
                    )
                }
            }

        assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
    }

    @Test
    fun `a host may close a table for today and the edit is protected`() {
        val (id, token) = newRestaurant()
        weeklySchedule(id, token)
        materialize(id, token, days = 7)
        val table = addTable(id, token, "T7", seats = 4)
        val hostToken = TestIdentity.token(scopes = listOf(id to listOf("HOST")))

        val edited =
            runBlocking {
                schedules().editToday(
                    EditTodayRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setNote("Sto T7 je pokvaren")
                        .addExceptions(
                            TableException
                                .newBuilder()
                                .setTableId(table.id)
                                .setKind("CLOSED")
                                .setReason("Slomljena noga")
                                .build(),
                        ).build(),
                    auth(hostToken),
                )
            }

        assertEquals("TODAY_EDIT", edited.source)
        assertEquals(1, edited.exceptionsCount)
        assertEquals("CLOSED", edited.getExceptions(0).kind)

        // And tonight's materialisation must not undo it.
        materialize(id, token, days = 7)
        val afterJob =
            runBlocking {
                schedules().getBusinessDay(
                    GetBusinessDayRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setDate(protoDate(today()))
                        .build(),
                    auth(token),
                )
            }
        assertEquals("TODAY_EDIT", afterJob.source)
        assertEquals("Sto T7 je pokvaren", afterJob.note)
    }

    @Test
    fun `a server may not edit today's schedule`() {
        val (id, _) = newRestaurant()
        val serverToken = TestIdentity.token(scopes = listOf(id to listOf("SERVER")))

        val failure =
            assertFailsWith<StatusException> {
                runBlocking {
                    schedules().editToday(
                        EditTodayRequest
                            .newBuilder()
                            .setRestaurantId(protoUuid(id))
                            .setStatus("CLOSED")
                            .build(),
                        auth(serverToken),
                    )
                }
            }

        assertEquals(Status.Code.PERMISSION_DENIED, failure.status.code)
    }

    @Test
    fun `preview reports what would change and what is protected`() {
        val (id, token) = newRestaurant()
        weeklySchedule(id, token)
        materialize(id, token, days = 7)
        runBlocking {
            schedules().overrideBusinessDay(
                OverrideBusinessDayRequest
                    .newBuilder()
                    .setRestaurantId(protoUuid(id))
                    .setDate(protoDate(today().plusDays(1)))
                    .setStatus("CLOSED")
                    .build(),
                auth(token),
            )
        }

        val preview =
            runBlocking {
                schedules().previewDays(
                    PreviewDaysRequest
                        .newBuilder()
                        .setRestaurantId(protoUuid(id))
                        .setDays(7)
                        .build(),
                    auth(token),
                )
            }

        assertEquals(7, preview.daysCount)
        assertEquals(1, preview.protectedCount)
        assertTrue(preview.daysList.any { it.resolvedFrom.contains("Redovni raspored") })
    }

    // ---- events ------------------------------------------------------------

    @Test
    fun `every change is recorded in the outbox for the replica to consume`() {
        val (id, token) = newRestaurant()
        addTable(id, token, "T1", seats = 2)
        weeklySchedule(id, token)
        materialize(id, token, days = 3)

        val types =
            jdbc
                .sql("SELECT DISTINCT event_type FROM outbox_event WHERE partition_key = :restaurant")
                .param("restaurant", id.toString())
                .query(String::class.java)
                .list()

        assertTrue("restaurant.changed" in types)
        assertTrue("table.changed" in types)
        assertTrue("businessday.materialized" in types)
        assertNotNull(types.firstOrNull())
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
