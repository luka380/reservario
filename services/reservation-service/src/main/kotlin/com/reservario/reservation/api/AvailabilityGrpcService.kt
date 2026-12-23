package com.reservario.reservation.api

import com.google.protobuf.Empty
import com.reservario.contracts.reservation.v1.AvailabilityResponse
import com.reservario.contracts.reservation.v1.AvailabilityServiceGrpcKt
import com.reservario.contracts.reservation.v1.DayGrid
import com.reservario.contracts.reservation.v1.GetDayGridRequest
import com.reservario.contracts.reservation.v1.HoldSlotRequest
import com.reservario.contracts.reservation.v1.OccupiedRange
import com.reservario.contracts.reservation.v1.ReleaseHoldRequest
import com.reservario.contracts.reservation.v1.SearchAvailabilityRequest
import com.reservario.contracts.reservation.v1.SlotHold
import com.reservario.contracts.reservation.v1.UnitOccupancy
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.infrastructure.HoldStore
import com.reservario.reservation.infrastructure.ReservationProtos
import com.reservario.reservation.infrastructure.ReservationProtos.toLocalDateOrNull
import com.reservario.reservation.infrastructure.ReservationProtos.toUuidOrNull
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

@Component
class AvailabilityGrpcService(
    private val availability: AvailabilityService,
    private val holds: HoldStore,
    private val permissions: PermissionEvaluator,
    private val caller: CallerResolver,
) : AvailabilityServiceGrpcKt.AvailabilityServiceCoroutineImplBase() {
    /** Public: a guest has to be able to see what is free before deciding to sign in. */
    override suspend fun searchAvailability(request: SearchAvailabilityRequest): AvailabilityResponse =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            if (request.forStaff) permissions.require(caller.require(), "reservation:create", restaurantId)
            val date = request.date.toLocalDateOrNull() ?: throw DomainError.Invalid("date", "Obavezan")
            val result =
                availability.search(
                    restaurantId = restaurantId,
                    date = date,
                    partySize = request.partySize.takeIf { it > 0 } ?: 2,
                    preferredAt = if (request.hasPreferredAt()) Instant.ofEpochSecond(request.preferredAt.seconds) else null,
                    windowMinutes = request.windowMinutes.takeIf { it > 0 } ?: DEFAULT_WINDOW_MINUTES,
                    preferredAreaId = request.areaId.toUuidOrNull(),
                    forStaff = request.forStaff,
                )

            AvailabilityResponse
                .newBuilder()
                .setDate(ReservationProtos.date(result.date))
                .setOpen(result.open)
                .setClosedReason(result.closedReason.orEmpty())
                .setSource(result.source.name)
                .addAllOffers(
                    result.offers.map {
                        ReservationProtos
                            .offer(it.offer)
                            .toBuilder()
                            .setSeatingAt(ReservationProtos.timestamp(it.seatingAt))
                            .setTurnMinutes(it.turnMinutes)
                            .build()
                    },
                ).build()
        }

    /** Staff only: this shows who is sitting where, which a guest has no business seeing. */
    override suspend fun getDayGrid(request: GetDayGridRequest): DayGrid =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "reservation:read", restaurantId)
            val date = request.date.toLocalDateOrNull() ?: throw DomainError.Invalid("date", "Obavezan")
            val day = availability.dayGrid(restaurantId, date)

            DayGrid
                .newBuilder()
                .setDate(ReservationProtos.date(date))
                .setOpen(day.open)
                .addAllUnits(
                    day.units.map { unit ->
                        UnitOccupancy
                            .newBuilder()
                            .setTableUnitId(ReservationProtos.uuid(unit.unitId))
                            .setTableLabel(unit.tableLabel)
                            .setUnitLabel(unit.unitLabel)
                            .setAreaName(unit.areaName)
                            .setSeats(unit.seats)
                            .addAllBusy(
                                unit.busy.map {
                                    OccupiedRange
                                        .newBuilder()
                                        .setFrom(ReservationProtos.timestamp(it.from))
                                        .setTo(ReservationProtos.timestamp(it.to))
                                        .setKind(it.kind)
                                        .setReason(it.reason.orEmpty())
                                        .apply {
                                            it.occupancyId?.let { id -> occupancyId = ReservationProtos.uuid(id) }
                                            it.reservationId?.let { id -> reservationId = ReservationProtos.uuid(id) }
                                        }.build()
                                },
                            ).build()
                    },
                ).build()
        }

    /**
     * Holds a table while the guest fills in their details.
     *
     * A courtesy, not a guarantee: if Redis is down, booking still works, because the
     * exclusion constraint is what actually prevents a conflict.
     */
    override suspend fun holdSlot(request: HoldSlotRequest): SlotHold =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            val units = request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() }
            if (units.isEmpty()) throw DomainError.Invalid("tableUnitIds", "Obavezno")
            val seatingAt = Instant.ofEpochSecond(request.seatingAt.seconds)
            availability.requireHoldable(restaurantId, units, seatingAt)

            val token =
                holds.hold(restaurantId, units, seatingAt)
                    ?: throw DomainError.SlotTaken()
            SlotHold
                .newBuilder()
                .setHoldToken(token)
                .setExpiresInSeconds(HoldStore.TTL_SECONDS)
                .build()
        }

    override suspend fun releaseHold(request: ReleaseHoldRequest): Empty =
        mapDomainErrors {
            holds.release(
                requireId(request.restaurantId.toUuidOrNull()),
                request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() },
                Instant.ofEpochSecond(request.seatingAt.seconds),
                request.holdToken,
            )
            Empty.getDefaultInstance()
        }

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")

    private companion object {
        const val DEFAULT_WINDOW_MINUTES = 90
    }
}
