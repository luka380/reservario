package com.reservario.gateway.web

import com.reservario.contracts.common.v1.PageRequest
import com.reservario.contracts.reservation.v1.AssignTablesRequest
import com.reservario.contracts.reservation.v1.BlockTableRequest
import com.reservario.contracts.reservation.v1.CancelReservationRequest
import com.reservario.contracts.reservation.v1.CompleteReservationRequest
import com.reservario.contracts.reservation.v1.CreateReservationRequest
import com.reservario.contracts.reservation.v1.GetDayGridRequest
import com.reservario.contracts.reservation.v1.GetReservationRequest
import com.reservario.contracts.reservation.v1.HoldSlotRequest
import com.reservario.contracts.reservation.v1.ListGuestsRequest
import com.reservario.contracts.reservation.v1.ListReservationsRequest
import com.reservario.contracts.reservation.v1.LookupReservationRequest
import com.reservario.contracts.reservation.v1.MarkNoShowRequest
import com.reservario.contracts.reservation.v1.ModifyReservationRequest
import com.reservario.contracts.reservation.v1.NotifyTableReadyRequest
import com.reservario.contracts.reservation.v1.ReinstateReservationRequest
import com.reservario.contracts.reservation.v1.ReleaseBlockRequest
import com.reservario.contracts.reservation.v1.ReleaseHoldRequest
import com.reservario.contracts.reservation.v1.SearchAvailabilityRequest
import com.reservario.contracts.reservation.v1.SeatReservationRequest
import com.reservario.contracts.reservation.v1.SeatWalkInRequest
import com.reservario.contracts.reservation.v1.UpsertGuestRequest
import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.security.Permissions
import com.reservario.gateway.security.callerOrGuest
import com.reservario.gateway.security.currentCaller
import com.reservario.gateway.security.requireCaller
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Availability and reservations.
 *
 * Looking for a table and booking one is open to anyone; an account only saves typing. Whose
 * booking it is, and who else may touch it, is for reservation-service to say: it has the row.
 */
@RestController
@RequestMapping("/api")
class ReservationController(
    private val clients: ServiceClients,
    private val json: ProtoJson,
    private val permissions: Permissions,
) {
    /**
     * What is free, for a party of N, on a given day.
     *
     * The reply says where it came from: cache, projection or database.
     */
    @GetMapping("/restaurants/{restaurantId}/availability")
    suspend fun availability(
        @PathVariable restaurantId: String,
        @RequestParam date: String,
        @RequestParam partySize: Int,
        @RequestParam(required = false) preferredAt: String?,
        @RequestParam(defaultValue = "120") windowMinutes: Int,
        @RequestParam(required = false) areaId: String?,
    ): ResponseEntity<String> {
        val request =
            SearchAvailabilityRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setDate(Params.date(date))
                .setPartySize(partySize)
                .setWindowMinutes(windowMinutes)
        Params.instant(preferredAt, "preferredAt")?.let { request.preferredAt = it }
        areaId?.takeIf(String::isNotBlank)?.let { request.areaId = Params.uuid(it, "areaId") }
        return json.ok(clients.availabilityService.searchAvailability(request.build(), currentCaller().metadata()))
    }

    /** The day as a grid of tables against time: the host's view of the floor. */
    @GetMapping("/restaurants/{restaurantId}/day-grid")
    suspend fun dayGrid(
        @PathVariable restaurantId: String,
        @RequestParam date: String,
    ): ResponseEntity<String> {
        permissions.require("reservation:read", restaurantId)
        return json.ok(
            clients.availabilityService.getDayGrid(
                GetDayGridRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setDate(Params.date(date))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /**
     * Holds a slot while the guest fills in their name.
     *
     * Without this, two people who both saw the same free table race each other to the
     * exclusion constraint and the loser gets an error after typing everything in.
     */
    @PostMapping("/restaurants/{restaurantId}/holds")
    suspend fun hold(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> =
        json.ok(
            clients.availabilityService.holdSlot(
                json
                    .parse(body, HoldSlotRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )

    @DeleteMapping("/restaurants/{restaurantId}/holds")
    suspend fun releaseHold(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        clients.availabilityService.releaseHold(
            json
                .parse(body, ReleaseHoldRequest.newBuilder())
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    // ---- reservations -----------------------------------------------------

    @PostMapping("/restaurants/{restaurantId}/reservations")
    suspend fun create(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        val caller = callerOrGuest()
        return json.created(
            clients.reservationService.createReservation(
                json
                    .parse(body, CreateReservationRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                caller.metadata(),
            ),
        )
    }

    @GetMapping("/restaurants/{restaurantId}/reservations")
    suspend fun list(
        @PathVariable restaurantId: String,
        @RequestParam(required = false) date: String?,
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<String> {
        permissions.require("reservation:read", restaurantId)
        val request =
            ListReservationsRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setStatus(status.orEmpty())
                .setPage(PageRequest.newBuilder().setSize(size).setCursor(cursor.orEmpty()))
        date?.takeIf(String::isNotBlank)?.let { request.date = Params.date(it) }
        return json.ok(clients.reservationService.listReservations(request.build(), currentCaller().metadata()))
    }

    /**
     * A guest's own bookings, across every restaurant.
     *
     * The user id comes from the verified token, never from a parameter — otherwise anyone
     * could read anyone else's dinner plans by changing a number in the URL.
     */
    @GetMapping("/me/reservations")
    suspend fun mine(
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<String> {
        val token = requireCaller()
        return json.ok(
            clients.reservationService.listReservations(
                ListReservationsRequest
                    .newBuilder()
                    .setGuestUserId(Params.uuid(token.subject.toString()))
                    .setPage(PageRequest.newBuilder().setSize(size).setCursor(cursor.orEmpty()))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** For whoever has an account: their own booking, or one at a restaurant they work for. */
    @GetMapping("/reservations/{idOrCode}")
    suspend fun get(
        @PathVariable idOrCode: String,
    ): ResponseEntity<String> {
        requireCaller()
        val request =
            GetReservationRequest.newBuilder().apply {
                if (runCatching { java.util.UUID.fromString(idOrCode) }.isSuccess) {
                    id = Params.uuid(idOrCode)
                } else {
                    code = idOrCode
                }
            }
        return json.ok(clients.reservationService.getReservation(request.build(), currentCaller().metadata()))
    }

    /** For whoever has only the code: it takes something else about the booking as well. */
    @PostMapping("/reservations/lookup")
    suspend fun lookup(
        @RequestBody body: String,
    ): ResponseEntity<String> =
        json.ok(
            clients.reservationService.lookupReservation(
                json.parse(body, LookupReservationRequest.newBuilder()).build(),
                currentCaller().metadata(),
            ),
        )

    @PutMapping("/reservations/{id}")
    suspend fun modify(
        @PathVariable id: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        val caller = callerOrGuest()
        return json.ok(
            clients.reservationService.modifyReservation(
                json
                    .parse(body, ModifyReservationRequest.newBuilder())
                    .setId(Params.uuid(id))
                    .build(),
                caller.metadata(),
            ),
        )
    }

    @PostMapping("/reservations/{id}/cancel")
    suspend fun cancel(
        @PathVariable id: String,
        @RequestBody(required = false) body: String?,
    ): ResponseEntity<String> {
        val caller = callerOrGuest()
        return json.ok(
            clients.reservationService.cancelReservation(
                json
                    .parse(body, CancelReservationRequest.newBuilder())
                    .setId(Params.uuid(id))
                    .build(),
                caller.metadata(),
            ),
        )
    }

    @PostMapping("/reservations/{id}/seat")
    suspend fun seat(
        @PathVariable id: String,
    ): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.reservationService.seatReservation(
                SeatReservationRequest.newBuilder().setId(Params.uuid(id)).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/reservations/{id}/complete")
    suspend fun complete(
        @PathVariable id: String,
    ): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.reservationService.completeReservation(
                CompleteReservationRequest.newBuilder().setId(Params.uuid(id)).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/reservations/{id}/no-show")
    suspend fun noShow(
        @PathVariable id: String,
    ): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.reservationService.markNoShow(
                MarkNoShowRequest.newBuilder().setId(Params.uuid(id)).build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Takes a no-show back: they came after all, or somebody pressed the wrong button. */
    @PostMapping("/reservations/{id}/reinstate")
    suspend fun reinstate(
        @PathVariable id: String,
    ): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.reservationService.reinstateReservation(
                ReinstateReservationRequest.newBuilder().setId(Params.uuid(id)).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/reservations/{id}/table-ready")
    suspend fun tableReady(
        @PathVariable id: String,
    ): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.reservationService.notifyTableReady(
                NotifyTableReadyRequest.newBuilder().setId(Params.uuid(id)).build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Seats people who came without a booking. */
    @PostMapping("/restaurants/{restaurantId}/walk-ins")
    suspend fun walkIn(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("reservation:seat", restaurantId)
        return json.created(
            clients.reservationService.seatWalkIn(
                json
                    .parse(body, SeatWalkInRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Moving a party to different tables, including a merge of two into one. Their bill follows them. */
    @PostMapping("/reservations/{id}/tables")
    suspend fun assignTables(
        @PathVariable id: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.reservationService.assignTables(
                json
                    .parse(body, AssignTablesRequest.newBuilder())
                    .setId(Params.uuid(id))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    // ---- blocks -----------------------------------------------------------

    /** Taking a table off the market for a private party or a repair. */
    @PostMapping("/restaurants/{restaurantId}/blocks")
    suspend fun block(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("table:manage", restaurantId)
        clients.reservationService.blockTable(
            json
                .parse(body, BlockTableRequest.newBuilder())
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping("/restaurants/{restaurantId}/blocks/{occupancyId}")
    suspend fun releaseBlock(
        @PathVariable restaurantId: String,
        @PathVariable occupancyId: String,
    ): ResponseEntity<String> {
        permissions.require("table:manage", restaurantId)
        clients.reservationService.releaseBlock(
            ReleaseBlockRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setOccupancyId(Params.uuid(occupancyId, "occupancyId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    // ---- guest book -------------------------------------------------------

    @GetMapping("/restaurants/{restaurantId}/guests")
    suspend fun guests(
        @PathVariable restaurantId: String,
        @RequestParam(required = false) query: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "25") size: Int,
    ): ResponseEntity<String> {
        permissions.require("reservation:read", restaurantId)
        return json.ok(
            clients.reservationService.listGuests(
                ListGuestsRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setQuery(query.orEmpty())
                    .setPage(PageRequest.newBuilder().setSize(size).setCursor(cursor.orEmpty()))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/restaurants/{restaurantId}/guests")
    suspend fun upsertGuest(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("reservation:modify", restaurantId)
        return json.ok(
            clients.reservationService.upsertGuest(
                json
                    .parse(body, UpsertGuestRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }
}
