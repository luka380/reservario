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
import com.reservario.contracts.reservation.v1.LookupReservationRequest
import com.reservario.contracts.reservation.v1.MarkNoShowRequest
import com.reservario.contracts.reservation.v1.ModifyReservationRequest
import com.reservario.contracts.reservation.v1.NotifyTableReadyRequest
import com.reservario.contracts.reservation.v1.ReinstateReservationRequest
import com.reservario.contracts.reservation.v1.ReleaseBlockRequest
import com.reservario.contracts.reservation.v1.ReservationServiceGrpcKt
import com.reservario.contracts.reservation.v1.ResumeSeatingRequest
import com.reservario.contracts.reservation.v1.SeatReservationRequest
import com.reservario.contracts.reservation.v1.SeatWalkInRequest
import com.reservario.contracts.reservation.v1.StopSeatingRequest
import com.reservario.contracts.reservation.v1.StopSeatingResponse
import com.reservario.contracts.reservation.v1.UpsertGuestRequest
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.reservation.application.AvailabilityService
import com.reservario.reservation.application.BookingLookup
import com.reservario.reservation.application.BookingRequest
import com.reservario.reservation.application.BookingService
import com.reservario.reservation.application.Doors
import com.reservario.reservation.application.GuestBook
import com.reservario.reservation.application.GuestDetails
import com.reservario.reservation.application.ReservationChange
import com.reservario.reservation.application.ReservationLifecycleService
import com.reservario.reservation.application.WalkInParty
import com.reservario.reservation.application.WalkIns
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.HoldStore
import com.reservario.reservation.infrastructure.ReplicaRepository
import com.reservario.reservation.infrastructure.ReplicaRestaurant
import com.reservario.reservation.infrastructure.ReservationProtos
import com.reservario.reservation.infrastructure.ReservationProtos.toLocalDateOrNull
import com.reservario.reservation.infrastructure.ReservationProtos.toUuidOrNull
import com.reservario.reservation.infrastructure.ReservationRepository
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID
import com.reservario.contracts.reservation.v1.Guest as ProtoGuest
import com.reservario.contracts.reservation.v1.Reservation as ProtoReservation

@Component
class ReservationGrpcService(
    private val booking: BookingService,
    private val lifecycle: ReservationLifecycleService,
    private val walkIns: WalkIns,
    private val availability: AvailabilityService,
    private val reservations: ReservationRepository,
    private val guests: GuestRepository,
    private val guestBook: GuestBook,
    private val lookup: BookingLookup,
    private val replica: ReplicaRepository,
    private val doors: Doors,
    private val permissions: PermissionEvaluator,
    private val caller: CallerResolver,
    private val holds: HoldStore,
) : ReservationServiceGrpcKt.ReservationServiceCoroutineImplBase() {
    private val turns = Semaphore(CLAIMS_AT_ONCE)

    override suspend fun createReservation(request: CreateReservationRequest): ProtoReservation =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            val date = request.date.toLocalDateOrNull() ?: throw DomainError.Invalid("date", "Obavezan")
            val actor = caller.optional()

            // Staff bookings and walk-ins are a different act from a guest booking for
            // themselves, and need the permission that says so.
            val source = request.source.ifBlank { "WEB" }
            if (source != "WEB" && source !in STAFF_SOURCES) throw DomainError.Invalid("source", "Nepoznat izvor: $source")
            if (source in STAFF_SOURCES) {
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
                claimingTables {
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
                            source = source,
                            language = languageOf(request.language),
                            // A host taking a call is not the guest, and must not end up owning the booking.
                            guestUserId = actor?.subject.takeIf { request.source !in STAFF_SOURCES },
                        ),
                    )
                }
            refresh(reservation)
            toProto(reservation)
        }

    override suspend fun getReservation(request: GetReservationRequest): ProtoReservation =
        mapDomainErrors {
            val actor = caller.require()
            val id = request.id.toUuidOrNull()
            if (id == null) {
                val code = request.code.ifBlank { throw DomainError.Invalid("id", "Navedite id ili šifru rezervacije") }
                // The same answer for a stranger's booking as for none, or trying codes would
                // show which are real.
                val found = lifecycle.getByCode(code)?.takeIf { owns(actor, it) || readsAt(actor, it.restaurantId) }
                toProto(found ?: throw DomainError.NotFound("reservation", code))
            } else {
                val reservation = lifecycle.get(id)
                if (!owns(actor, reservation)) permissions.require(actor, "reservation:read", reservation.restaurantId)
                toProto(reservation)
            }
        }

    /** Open to anyone, which is why it takes proof and counts the wrong guesses. */
    override suspend fun lookupReservation(request: LookupReservationRequest): ProtoReservation =
        mapDomainErrors {
            val found = lookup.find(request.code, request.contact)
            ReservationProtos.reservationForGuest(found).at(replica.restaurant(found.restaurantId))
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
            val byStaff = authorise(existing, "reservation:modify", request.contact)
            val modified =
                claimingTables {
                    lifecycle.modify(
                        id = existing.id,
                        change =
                            ReservationChange(
                                seatingAt = if (request.hasSeatingAt()) Instant.ofEpochSecond(request.seatingAt.seconds) else null,
                                partySize = request.partySize.takeIf { it > 0 },
                                guestNote = request.guestNote.ifBlank { null },
                                staffNote = request.staffNote.ifBlank { null },
                            ),
                        byStaff = byStaff,
                        expectedVersion = request.expectedVersion,
                    )
                }
            refresh(modified)
            if (modified.businessDate != existing.businessDate) refresh(existing)
            toProto(modified)
        }

    override suspend fun cancelReservation(request: CancelReservationRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            val byStaff = authorise(existing, "reservation:cancel", request.contact)
            val cancelled =
                lifecycle.cancel(existing.id, request.reason.ifBlank { null }, caller.optional()?.subject, byStaff)
            refresh(cancelled)
            toProto(cancelled)
        }

    override suspend fun seatReservation(request: SeatReservationRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            permissions.require(caller.require(), "reservation:seat", existing.restaurantId)
            val seated = claimingTables { lifecycle.seat(existing.id) }
            refresh(seated)
            toProto(seated)
        }

    override suspend fun seatWalkIn(request: SeatWalkInRequest): ProtoReservation =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "reservation:seat", restaurantId)
            val seated =
                claimingTables {
                    walkIns.seat(
                        WalkInParty(
                            restaurantId = restaurantId,
                            unitIds = request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() },
                            guests = request.partySize,
                            name = request.name.ifBlank { null },
                        ),
                    )
                }
            refresh(seated)
            toProto(seated)
        }

    override suspend fun reinstateReservation(request: ReinstateReservationRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            permissions.require(caller.require(), "reservation:modify", existing.restaurantId)
            val back = claimingTables { lifecycle.reinstate(existing.id) }
            refresh(back)
            toProto(back)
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

    override suspend fun notifyTableReady(request: NotifyTableReadyRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            permissions.require(caller.require(), "reservation:seat", existing.restaurantId)
            toProto(lifecycle.tableReady(existing.id))
        }

    /** Anything but the two languages there are texts in is a mistake in the request. */
    private fun languageOf(raw: String): String =
        when (val language = raw.lowercase().substringBefore('-')) {
            "" -> "sr"
            "sr", "en" -> language
            else -> throw DomainError.Invalid("language", "Jezik može biti sr ili en")
        }

    override suspend fun assignTables(request: AssignTablesRequest): ProtoReservation =
        mapDomainErrors {
            val existing = lifecycle.get(requireId(request.id.toUuidOrNull()))
            permissions.require(caller.require(), "reservation:assign", existing.restaurantId)
            val reassigned =
                claimingTables { lifecycle.assignTables(existing.id, request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() }) }
            refresh(reassigned)
            toProto(reassigned)
        }

    override suspend fun blockTable(request: BlockTableRequest): Empty =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "table:manage", restaurantId)
            val from = Instant.ofEpochSecond(request.from.seconds)
            val to = Instant.ofEpochSecond(request.to.seconds)
            claimingTables {
                lifecycle.blockTables(
                    restaurantId = restaurantId,
                    unitIds = request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() },
                    from = from,
                    to = to,
                    reason = request.reason.ifBlank { null },
                    by = caller.require().subject,
                )
            }
            availability.forgetPeriod(restaurantId, from, to)
            Empty.getDefaultInstance()
        }

    override suspend fun releaseBlock(request: ReleaseBlockRequest): Empty =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "table:manage", restaurantId)
            val released = lifecycle.releaseBlock(restaurantId, requireId(request.occupancyId.toUuidOrNull()))
            availability.forgetPeriod(restaurantId, released.from, released.to)
            Empty.getDefaultInstance()
        }

    override suspend fun stopSeating(request: StopSeatingRequest): StopSeatingResponse =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "restaurant:write", restaurantId)
            StopSeatingResponse.newBuilder().addAllOccupiedTables(doors.close(restaurantId)).build()
        }

    override suspend fun resumeSeating(request: ResumeSeatingRequest): Empty =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "restaurant:write", restaurantId)
            doors.reopen(restaurantId)
            Empty.getDefaultInstance()
        }

    override suspend fun upsertGuest(request: UpsertGuestRequest): ProtoGuest =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "reservation:modify", restaurantId)
            val saved =
                guestBook.save(
                    restaurantId = restaurantId,
                    id = request.id.toUuidOrNull(),
                    details =
                        GuestDetails(
                            fullName = request.fullName,
                            phone = request.phone.ifBlank { null },
                            email = request.email.ifBlank { null },
                            tags = request.tagsList,
                            note = request.note.ifBlank { null },
                        ),
                )
            ReservationProtos.guest(saved)
        }

    override suspend fun listGuests(request: ListGuestsRequest): ListGuestsResponse =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            permissions.require(caller.require(), "reservation:read", restaurantId)
            ListGuestsResponse
                .newBuilder()
                .addAllGuests(
                    guestBook
                        .search(restaurantId, request.query, PAGE_SIZE)
                        .map(ReservationProtos::guest),
                ).build()
        }

    // ---- helpers -----------------------------------------------------------

    /**
     * Waits for its turn, holding neither a thread nor a connection. However many book at once,
     * most of the connections stay free for whoever is only looking.
     */
    private suspend fun <T> claimingTables(work: () -> T): T = turns.withPermit { work() }

    /**
     * Rebuilds the day this reservation touches.
     *
     * Done at the composition point rather than inside the application services, which would
     * make the booking path depend on the read path it exists to feed.
     */
    private fun refresh(reservation: Reservation) {
        availability.invalidate(reservation.restaurantId, reservation.businessDate)
    }

    /**
     * Whether the caller may change this booking, and whether they do so as staff.
     *
     * Its owner may, somebody without an account who can say how the restaurant would reach
     * them may, and staff of this restaurant with [permission] may. The first two are held to a
     * guest's rules. A guest's account has no permission at any restaurant, only its own bookings.
     */
    private fun authorise(
        reservation: Reservation,
        permission: String,
        contact: String,
    ): Boolean {
        if (contact.isNotBlank()) {
            lookup.verify(reservation, contact)
            return false
        }
        val actor = caller.require()
        if (owns(actor, reservation)) return false
        permissions.require(actor, permission, reservation.restaurantId)
        return true
    }

    private fun readsAt(
        actor: AccessToken,
        restaurantId: UUID,
    ): Boolean = permissions.has(actor, "reservation:read", restaurantId)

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
        val places = found.map { it.restaurantId }.distinct().associateWith(replica::restaurant)
        return found.map { reservation ->
            val seen =
                if (reservation.restaurantId in staffAt) {
                    ReservationProtos.reservation(reservation, guestById[reservation.guestId])
                } else {
                    ReservationProtos.reservationForGuest(reservation)
                }
            seen.at(places[reservation.restaurantId])
        }
    }

    private fun ProtoReservation.at(restaurant: ReplicaRestaurant?): ProtoReservation =
        if (restaurant == null) this else toBuilder().setPlace(ReservationProtos.place(restaurant)).build()

    private fun toProto(reservation: Reservation): ProtoReservation = toProtos(listOf(reservation)).single()

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")

    private companion object {
        const val PAGE_SIZE = 100

        /** Of the ten connections there are. */
        const val CLAIMS_AT_ONCE = 4
        val STAFF_SOURCES = setOf("PHONE", "STAFF")
    }
}
