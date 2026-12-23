package com.reservario.restaurant

import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.BusinessDate
import com.reservario.contracts.restaurant.v1.CreateRestaurantRequest
import com.reservario.contracts.restaurant.v1.DefineCombinationRequest
import com.reservario.contracts.restaurant.v1.FloorPlanRequest
import com.reservario.contracts.restaurant.v1.GetBusinessDayRequest
import com.reservario.contracts.restaurant.v1.GetDayRosterRequest
import com.reservario.contracts.restaurant.v1.MaterializeRequest
import com.reservario.contracts.restaurant.v1.PlanShiftRequest
import com.reservario.contracts.restaurant.v1.RestaurantServiceGrpcKt
import com.reservario.contracts.restaurant.v1.ScheduleRule
import com.reservario.contracts.restaurant.v1.ScheduleServiceGrpcKt
import com.reservario.contracts.restaurant.v1.ServiceWindow
import com.reservario.contracts.restaurant.v1.StaffServiceGrpcKt
import com.reservario.contracts.restaurant.v1.UpsertAreaRequest
import com.reservario.contracts.restaurant.v1.UpsertPlanRequest
import com.reservario.contracts.restaurant.v1.UpsertRuleRequest
import com.reservario.contracts.restaurant.v1.UpsertStaffRequest
import com.reservario.contracts.restaurant.v1.UpsertTableRequest
import com.reservario.platform.grpc.CallContext
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** Everything the tests below say to the service, through the same door a caller uses. */
class RestaurantWorld(
    channel: ManagedChannel,
) {
    val restaurants = RestaurantServiceGrpcKt.RestaurantServiceCoroutineStub(channel)
    val schedules = ScheduleServiceGrpcKt.ScheduleServiceCoroutineStub(channel)
    val staff = StaffServiceGrpcKt.StaffServiceCoroutineStub(channel)

    data class House(
        val id: UUID,
        val ownerId: UUID,
        val token: String,
    ) {
        val proto: ProtoUuid get() = proto(id)

        fun tokenFor(
            role: String,
            userId: UUID = UUID.randomUUID(),
        ) = TestIdentity.token(userId, scopes = listOf(id to listOf(role)))
    }

    suspend fun open(
        ownerId: UUID = UUID.randomUUID(),
        token: String = TestIdentity.token(ownerId, scopes = listOf(null to listOf("ADMIN"))),
        slug: String = "kafana-${UUID.randomUUID().toString().takeLast(8)}",
    ): House {
        val created =
            restaurants.createRestaurant(
                CreateRestaurantRequest
                    .newBuilder()
                    .setSlug(slug)
                    .setName("Kafana Tri Šešira")
                    .build(),
                auth(token),
            )
        val id = UUID.fromString(created.id.value)
        return House(id, ownerId, TestIdentity.token(ownerId, scopes = listOf(id to listOf("OWNER"))))
    }

    suspend fun area(
        house: House,
        name: String = "Sala",
    ) = restaurants.upsertArea(
        UpsertAreaRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setName(name)
            .setIndoor(true)
            .build(),
        auth(house.token),
    )

    suspend fun table(
        house: House,
        label: String,
        seats: Int = 4,
        change: UpsertTableRequest.Builder.() -> Unit = {},
    ) = restaurants.upsertTable(
        UpsertTableRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setLabel(label)
            .setSeatsMin(1)
            .setSeatsMax(seats)
            .setDivisible(true)
            .setCombinable(true)
            .apply(change)
            .build(),
        auth(house.token),
    )

    suspend fun plan(house: House) =
        restaurants.getFloorPlan(FloorPlanRequest.newBuilder().setRestaurantId(house.proto).build(), auth(house.token))

    suspend fun combination(
        house: House,
        label: String,
        units: List<ProtoUuid>,
        id: ProtoUuid = ProtoUuid.getDefaultInstance(),
    ) = restaurants.defineCombination(
        DefineCombinationRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setId(id)
            .setLabel(label)
            .setSeatsMin(5)
            .setSeatsMax(8)
            .addAllTableUnitIds(units)
            .build(),
        auth(house.token),
    )

    /** Open every evening from 18 to 23, published for the coming days. */
    suspend fun openEveryEvening(
        house: House,
        days: Int = 7,
        areas: List<ProtoUuid> = emptyList(),
    ): ScheduleRule {
        val plan =
            schedules.upsertPlan(
                UpsertPlanRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setName("Redovni raspored")
                    .build(),
                auth(house.token),
            )
        val rule = schedules.upsertRule(everyEvening(house, plan.id, areas), auth(house.token))
        materialize(house, days)
        return rule
    }

    fun everyEvening(
        house: House,
        planId: ProtoUuid,
        areas: List<ProtoUuid> = emptyList(),
    ): UpsertRuleRequest =
        UpsertRuleRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setPlanId(planId)
            .setRecurrence("DAILY")
            .addWindows(evening().toBuilder().addAllAreaIds(areas))
            .build()

    fun evening(
        opens: String = "18:00",
        closes: String = "23:00",
    ): ServiceWindow =
        ServiceWindow
            .newBuilder()
            .setName("Večera")
            .setOpensAt(opens)
            .setClosesAt(closes)
            .setSlotMode("FIXED")
            .setSlotIntervalMinutes(30)
            .setLastSeatingMinutesBeforeClose(60)
            .build()

    suspend fun materialize(
        house: House,
        days: Int = 7,
    ) = schedules.materialize(
        MaterializeRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setDays(days)
            .build(),
        auth(house.token),
    )

    suspend fun day(
        house: House,
        date: LocalDate,
    ) = schedules.getBusinessDay(
        GetBusinessDayRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setDate(proto(date))
            .build(),
    )

    suspend fun hire(
        house: House,
        name: String = "Marko Petrović",
        userId: UUID = UUID.randomUUID(),
    ) = staff.upsertStaff(
        UpsertStaffRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setUserId(proto(userId))
            .setDisplayName(name)
            .setPosition("SERVER")
            .build(),
        auth(house.token),
    )

    suspend fun shift(
        house: House,
        staffId: ProtoUuid,
        date: LocalDate,
        from: Int = 16,
        hours: Long = 8,
    ) = staff.planShift(
        PlanShiftRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setStaffId(staffId)
            .setBusinessDate(proto(date))
            .setStartsAt(at(date, from))
            .setEndsAt(at(date, from, hours))
            .build(),
        auth(house.token),
    )

    suspend fun roster(
        house: House,
        date: LocalDate,
    ) = staff.getDayRoster(
        GetDayRosterRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setBusinessDate(proto(date))
            .build(),
        auth(house.token),
    )

    companion object {
        val ZONE: ZoneId = ZoneId.of("Europe/Belgrade")

        fun today(): LocalDate = LocalDate.now(ZONE)

        fun auth(token: String) = Metadata().apply { put(CallContext.AUTH_HEADER, "Bearer $token") }

        fun proto(id: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(id.toString()).build()

        fun proto(date: LocalDate): BusinessDate =
            BusinessDate
                .newBuilder()
                .setYear(date.year)
                .setMonth(date.monthValue)
                .setDay(date.dayOfMonth)
                .build()

        fun at(
            date: LocalDate,
            hour: Int,
            plusHours: Long = 0,
        ): Timestamp =
            Timestamp
                .newBuilder()
                .setSeconds(
                    date
                        .atTime(hour, 0)
                        .atZone(ZONE)
                        .plusHours(plusHours)
                        .toEpochSecond(),
                ).build()

        /** Runs [block] and answers how it was refused. It has to be. */
        fun refusal(block: suspend () -> Unit): Status.Code =
            try {
                runBlocking { block() }
                Status.Code.OK
            } catch (e: StatusException) {
                e.status.code
            }
    }
}
