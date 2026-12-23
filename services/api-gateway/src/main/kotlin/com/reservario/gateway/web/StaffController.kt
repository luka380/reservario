package com.reservario.gateway.web

import com.reservario.contracts.restaurant.v1.AssignServerRequest
import com.reservario.contracts.restaurant.v1.CancelShiftRequest
import com.reservario.contracts.restaurant.v1.DeactivateStaffRequest
import com.reservario.contracts.restaurant.v1.GetDayRosterRequest
import com.reservario.contracts.restaurant.v1.ListMyShiftsRequest
import com.reservario.contracts.restaurant.v1.ListStaffRequest
import com.reservario.contracts.restaurant.v1.PlanShiftRequest
import com.reservario.contracts.restaurant.v1.PublishShiftsRequest
import com.reservario.contracts.restaurant.v1.RemoveAssignmentRequest
import com.reservario.contracts.restaurant.v1.RetireSectionRequest
import com.reservario.contracts.restaurant.v1.UpsertSectionRequest
import com.reservario.contracts.restaurant.v1.UpsertStaffRequest
import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.security.Permissions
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

/** Staff, shifts, sections, and who is looking after which tables tonight. */
@RestController
@RequestMapping("/api/restaurants/{restaurantId}")
class StaffController(
    private val clients: ServiceClients,
    private val json: ProtoJson,
    private val permissions: Permissions,
) {
    @GetMapping("/staff")
    suspend fun list(
        @PathVariable restaurantId: String,
        @RequestParam(defaultValue = "false") includeInactive: Boolean,
    ): ResponseEntity<String> {
        permissions.require("staff:read", restaurantId)
        return json.ok(
            clients.staffService.listStaff(
                ListStaffRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setIncludeInactive(includeInactive)
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/staff")
    suspend fun upsert(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("staff:manage", restaurantId)
        return json.ok(
            clients.staffService.upsertStaff(
                json
                    .parse(body, UpsertStaffRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Deactivation, not deletion: last month's shifts still name the person who worked them. */
    @DeleteMapping("/staff/{staffId}")
    suspend fun deactivate(
        @PathVariable restaurantId: String,
        @PathVariable staffId: String,
    ): ResponseEntity<String> {
        permissions.require("staff:manage", restaurantId)
        clients.staffService.deactivateStaff(
            DeactivateStaffRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setId(Params.uuid(staffId, "staffId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/sections")
    suspend fun upsertSection(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("assignment:manage", restaurantId)
        return json.ok(
            clients.staffService.upsertSection(
                json
                    .parse(body, UpsertSectionRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/sections/{sectionId}")
    suspend fun retireSection(
        @PathVariable restaurantId: String,
        @PathVariable sectionId: String,
    ): ResponseEntity<String> {
        permissions.require("assignment:manage", restaurantId)
        clients.staffService.retireSection(
            RetireSectionRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setId(Params.uuid(sectionId, "sectionId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    /** Whoever works here, looking at when they work. */
    @GetMapping("/shifts/mine")
    suspend fun myShifts(
        @PathVariable restaurantId: String,
        @RequestParam from: String,
        @RequestParam to: String,
    ): ResponseEntity<String> {
        requireCaller()
        return json.ok(
            clients.staffService.listMyShifts(
                ListMyShiftsRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setFrom(Params.date(from, "from"))
                    .setTo(Params.date(to, "to"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/shifts")
    suspend fun planShift(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("shift:manage", restaurantId)
        return json.created(
            clients.staffService.planShift(
                json
                    .parse(body, PlanShiftRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Publishing is what makes a draft rota visible to the people on it. */
    @PostMapping("/shifts/publish")
    suspend fun publish(
        @PathVariable restaurantId: String,
        @RequestParam date: String,
    ): ResponseEntity<String> {
        permissions.require("shift:manage", restaurantId)
        clients.staffService.publishShifts(
            PublishShiftsRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setBusinessDate(Params.date(date))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping("/shifts/{shiftId}")
    suspend fun cancelShift(
        @PathVariable restaurantId: String,
        @PathVariable shiftId: String,
    ): ResponseEntity<String> {
        permissions.require("shift:manage", restaurantId)
        clients.staffService.cancelShift(
            CancelShiftRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setShiftId(Params.uuid(shiftId, "shiftId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    /**
     * Puts a server on a table, an area or a section for part of their shift.
     *
     * Two servers cannot hold the same scope at the same time — the database refuses it — so
     * a double assignment comes back as a conflict rather than silently overwriting.
     */
    @PostMapping("/assignments")
    suspend fun assign(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("assignment:manage", restaurantId)
        return json.created(
            clients.staffService.assignServer(
                json
                    .parse(body, AssignServerRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/assignments/{assignmentId}")
    suspend fun unassign(
        @PathVariable restaurantId: String,
        @PathVariable assignmentId: String,
    ): ResponseEntity<String> {
        permissions.require("assignment:manage", restaurantId)
        clients.staffService.removeAssignment(
            RemoveAssignmentRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setId(Params.uuid(assignmentId, "assignmentId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/roster")
    suspend fun roster(
        @PathVariable restaurantId: String,
        @RequestParam date: String,
    ): ResponseEntity<String> {
        permissions.require("staff:read", restaurantId)
        return json.ok(
            clients.staffService.getDayRoster(
                GetDayRosterRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setBusinessDate(Params.date(date))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }
}
