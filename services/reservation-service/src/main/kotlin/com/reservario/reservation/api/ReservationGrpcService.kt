package com.reservario.reservation.api

import com.google.protobuf.Empty
import com.reservario.contracts.reservation.v1.AssignTablesRequest
import com.reservario.contracts.reservation.v1.BlockTableRequest
import com.reservario.contracts.reservation.v1.CancelReservationRequest
import com.reservario.contracts.reservation.v1.CompleteReservationRequest
import com.reservario.contracts.reservation.v1.CreateReservationRequest
import com.reservario.contracts.reservation.v1.GetReservationRequest
import com.reservario.contracts.reservation.v1.ListGuestsRequest
import com.reservario.contracts.reservation.v1.ListGuestsResponse
import com.reservario.contracts.reservation.v1.ListReservationsRequest
import com.reservario.contracts.reservation.v1.ListReservationsResponse
import com.reservario.contracts.reservation.v1.MarkNoShowRequest
import com.reservario.contracts.reservation.v1.ModifyReservationRequest
import com.reservario.contracts.reservation.v1.ReleaseBlockRequest
import com.reservario.contracts.reservation.v1.ReservationServiceGrpcKt
import com.reservario.contracts.reservation.v1.SeatReservationRequest
import com.reservario.contracts.reservation.v1.UpsertGuestRequest
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.application.BookingRequest
import com.reservario.reservation.application.BookingService
import com.reservario.reservation.application.ReservationLifecycleService
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.HoldStore
import com.reservario.reservation.infrastructure.ReservationProtos
import com.reservario.reservation.infrastructure.ReservationProtos.toLocalDateOrNull
import com.reservario.reservation.infrastructure.ReservationProtos.toUuidOrNull
import com.reservario.reservation.infrastructure.ReservationRepository
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID
import com.reservario.contracts.reservation.v1.Guest as ProtoGuest
import com.reservario.contracts.reservation.v1.Reservation as ProtoReservation

@Component
class ReservationGrpcService(
    private val booking: BookingService,
    private val lifecycle: ReservationLifecycleService,
    private val availability: AvailabilityService,
    private val reservations: ReservationRepository,
    private val guests: GuestRepository,
    private val permissions: PermissionEvaluator,
    private val caller: CallerResolver,
    private val holds: HoldStore,
) : ReservationServiceGrpcKt.ReservationServiceCoroutineImplBase() {
    override suspend fun createReservation(request: CreateReservationRequest): ProtoReservation =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            val date = request.date.toLocalDateOrNull() ?: throw DomainError.Invalid("date", "Obavezan")
            val actor = caller.optional()

            // Staff bookings and walk-ins are a different act from a guest booking for
            // themselves, and need the permission that says so.
            if (request.source in STAFF_SOURCES) {
                permissions.require(caller.require(), "reservation:create", restaurantId)
            }
            // Naming tables is only an *assignment* when the caller chose them. A guest who
            // taps a time is handed specific units by the availability search and holds them
            // while they type; sending those back is accepting an offer, not picking a
            // table, and demanding `reservation:assign` for it made the guest booking flow —
            // the product's main journey — impossible to complete.
            val requestedUnits = request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() }
            val seatingAt = Instant.ofEpochSecond(request.seatingAt.seconds)
            if (requestedUnits.isNotEmpty() &&
                !holds.covers(restaurantId, requestedUnits, seatingAt, request.holdToken)
            ) {
                permissions.require(caller.require(), "reservation:assign", restaurantId)
            }

            val reservation =
                booking.book(
                    BookingRequest(
                        restaurantId = restaurantId,
                        date = date,
                        seatingAt = seatingAt,
                        partySize = request.partySize,
                        requestedUnitIds = requestedUnits,
                        contactName = request.contactName.ifBlank { actor?.displayName.orEmpty() },
                        contactPhone = request.contactPhone.ifBlank { null },
                        contactEmail = request.contactEmail.ifBlank { null },
                        occasion = request.occasion.ifBlank { null },
                        guestNote = request.guestNote.ifBlank { null },
                        source = request.source.ifBlank { "WEB" },
                        guestUserId = actor?.subject,
                    ),
                )
            refresh(reservation)
            toProto(reservation)
        }

    override suspend fun getReservation(request: GetReservationRequest): ProtoReservation =
        mapDomainErrors {
            val reservation =
                request.id.toUuidOrNull()?.let(lifecycle::get)
                    ?: request.code.takeIf(String::isNotBlank)?.let(lifecycle::getByCode)
                    ?: throw DomainError.Invalid("id", "Navedite id ili šifru rezervacije")
            requireVisibility(reservation)
            toProto(reservation)
        }

    override suspend fun listReservations(request: ListReservationsRequest): ListReservationsResponse =
        mapDomainErrors {
            val guestUserId = request.guestUserId.toUuidOrNull()
            val found =
                if (guestUserId != null) {
                    val actor = caller.require()
                    // A customer may list their own bookings; anyone else needs the read permission.
                    if (actor.subject != guestUserId) {
                        permissions.require(actor, "reservation:read", request.restaurantId.toUuidOrNull())
                    }
                    reservations.listForGuestUser(guestUserId, PAGE_SIZE)
                } else {
                    val restaurantId = requireId(request.restaurantId.toUuidOrNull())
                    permissions.require(caller.require(), "reservation:read", restaurantId)
                    val date = request.date.toLocalDateOrNull() ?: throw DomainError.Invalid("date", "Obavezan")
                    reservations.listByDay(restaurantId, date, request.status.ifBlank { null }?.let(::statusOf))
                }
            ListReservationsResponse.newBuilder().addAllReservations(toProtos(found)).build()
        }

    override suspend fun modifyReservation(request: ModifyReservationRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            requireOwnerOr(existing, "reservation:modify")
            val modified =
                lifecycle.modify(
                    id = existing.id,
                    seatingAt = if (request.hasSeatingAt()) Instant.ofEpochSecond(request.seatingAt.seconds) else null,
                    partySize = request.partySize.takeIf { it > 0 },
                    guestNote = request.guestNote.ifBlank { null },
                    staffNote = request.staffNote.ifBlank { null },
                    expectedVersion = request.expectedVersion,
                )
            refresh(modified)
            toProto(modified)
        }

    override suspend fun cancelReservation(request: CancelReservationRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            requireOwnerOr(existing, "reservation:cancel")
            val cancelled = lifecycle.cancel(existing.id, request.reason.ifBlank { null }, caller.optional()?.subject)
            refresh(cancelled)
            toProto(cancelled)
        }

    override suspend fun seatReservation(request: SeatReservationRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            permissions.require(caller.require(), "reservation:seat", existing.restaurantId)
            val seated = lifecycle.seat(existing.id)
            refresh(seated)
            toProto(seated)
        }

    override suspend fun completeReservation(request: CompleteReservationRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            permissions.require(caller.require(), "reservation:seat", existing.restaurantId)
            val completed = lifecycle.complete(existing.id)
            refresh(completed)
            toProto(completed)
        }

    override suspend fun markNoShow(request: MarkNoShowRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            permissions.require(caller.require(), "reservation:modify", existing.restaurantId)
            val noShow = lifecycle.markNoShow(existing.id)
            refresh(noShow)
            toProto(noShow)
        }

    override suspend fun assignTables(request: AssignTablesRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            permissions.require(caller.require(), "reservation:assign", existing.restaurantId)
            val reassigned =
                lifecycle.assignTables(existing.id, request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() })
            refresh(reassigned)
            toProto(reassigned)
        }

    override suspend fun blockTable(request: BlockTableRequest): Empty =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "table:manage", restaurantId)
            lifecycle.blockTables(
                restaurantId = restaurantId,
                unitIds = request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() },
                from = Instant.ofEpochSecond(request.from.seconds),
                to = Instant.ofEpochSecond(request.to.seconds),
                reason = request.reason.ifBlank { null },
                by = caller.require().subject,
            )
            Empty.getDefaultInstance()
        }

    override suspend fun releaseBlock(request: ReleaseBlockRequest): Empty =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "table:manage", restaurantId)
            lifecycle.releaseBlock(restaurantId, requireId(request.occupancyId.toUuidOrNull()))
            Empty.getDefaultInstance()
        }

    override suspend fun upsertGuest(request: UpsertGuestRequest): ProtoGuest =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "reservation:modify", restaurantId)
            val guest =
                guests.findOrCreate(
                    restaurantId = restaurantId,
                    userId = request.userId.toUuidOrNull(),
                    fullName = request.fullName,
                    phone = request.phone.ifBlank { null },
                    email = request.email.ifBlank { null },
                )
            val updated =
                guest.copy(
                    fullName = request.fullName.ifBlank { guest.fullName },
                    phone = request.phone.ifBlank { guest.phone },
                    email = request.email.ifBlank { guest.email },
                    tags = request.tagsList.ifEmpty { guest.tags },
                    note = request.note.ifBlank { guest.note },
                )
            guests.update(restaurantId, updated)
            ReservationProtos.guest(updated)
        }

    override suspend fun listGuests(request: ListGuestsRequest): ListGuestsResponse =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "reservation:read", restaurantId)
            ListGuestsResponse
                .newBuilder()
                .addAllGuests(
                    guests
                        .search(restaurantId, request.query.ifBlank { null }, PAGE_SIZE)
                        .map(ReservationProtos::guest),
                ).build()
        }

    // ---- helpers -----------------------------------------------------------

    /**
     * Rebuilds the day this reservation touches.
     *
     * Done at the composition point rather than inside the application services, which would
     * make the booking path depend on the read path it exists to feed.
     */
    private fun refresh(reservation: Reservation) {
        availability.invalidate(reservation.restaurantId, reservation.businessDate)
    }

    private fun requireVisibility(reservation: Reservation) {
        val actor = caller.optional() ?: return
        if (owns(actor, reservation)) return
        permissions.require(actor, "reservation:read", reservation.restaurantId)
    }

    private fun requireOwnerOr(
        reservation: Reservation,
        permission: String,
    ) {
        val actor = caller.require()
        if (owns(actor, reservation)) return
        permissions.require(actor, permission, reservation.restaurantId)
    }

    private fun owns(
        actor: AccessToken,
        reservation: Reservation,
    ): Boolean = reservation.guestId?.let { guests.find(it)?.userId } == actor.subject

    private fun statusOf(raw: String) =
        runCatching { ReservationStatus.valueOf(raw) }
            .getOrElse { throw DomainError.Invalid("status", "Nepoznat status: $raw") }

    /**
     * The reservation as this caller may see it.
     *
     * What the staff write about a guest is for the staff. A guest reading their own booking,
     * or anyone holding its code, gets the booking without it.
     */
    private fun toProtos(found: List<Reservation>): List<ProtoReservation> {
        val actor = caller.optional()
        val staffAt =
            found.map { it.restaurantId }.distinct().filter { restaurant ->
                actor != null && permissions.has(actor, "reservation:read", restaurant)
            }
        val guestById = guests.findAll(found.filter { it.restaurantId in staffAt }.mapNotNull { it.guestId }.distinct())
        return found.map { reservation ->
            if (reservation.restaurantId in staffAt) {
                ReservationProtos.reservation(reservation, guestById[reservation.guestId])
            } else {
                ReservationProtos.reservationForGuest(reservation)
            }
        }
    }

    private fun toProto(reservation: Reservation): ProtoReservation = toProtos(listOf(reservation)).single()

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")

    private companion object {
        const val PAGE_SIZE = 100
        val STAFF_SOURCES = setOf("PHONE", "WALK_IN", "STAFF")
    }
}
