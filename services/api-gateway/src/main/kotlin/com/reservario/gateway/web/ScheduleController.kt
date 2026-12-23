package com.reservario.gateway.web

import com.reservario.contracts.restaurant.v1.DeleteRuleRequest
import com.reservario.contracts.restaurant.v1.EditTodayRequest
import com.reservario.contracts.restaurant.v1.GetBusinessDayRequest
import com.reservario.contracts.restaurant.v1.GetTurnTimesRequest
import com.reservario.contracts.restaurant.v1.ListBusinessDaysRequest
import com.reservario.contracts.restaurant.v1.ListPlansRequest
import com.reservario.contracts.restaurant.v1.MaterializeRequest
import com.reservario.contracts.restaurant.v1.OverrideBusinessDayRequest
import com.reservario.contracts.restaurant.v1.PreviewDaysRequest
import com.reservario.contracts.restaurant.v1.ResetBusinessDayRequest
import com.reservario.contracts.restaurant.v1.SetTurnTimesRequest
import com.reservario.contracts.restaurant.v1.UpsertPlanRequest
import com.reservario.contracts.restaurant.v1.UpsertRuleRequest
import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.security.Permissions
import com.reservario.gateway.security.currentCaller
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
 * Opening hours: the recurring rules, and the days they produce.
 *
 * The three levels of write have three different permissions, which is the point of the
 * design: a host may shorten *today*, a manager may override a *future date*, and only a
 * manager may change the *recurring template* that every other day comes from.
 */
@RestController
@RequestMapping("/api/restaurants/{restaurantId}")
class ScheduleController(
    private val clients: ServiceClients,
    private val json: ProtoJson,
    private val permissions: Permissions,
) {
    @GetMapping("/schedule/plans")
    suspend fun plans(
        @PathVariable restaurantId: String,
    ): ResponseEntity<String> {
        permissions.require("schedule:read", restaurantId)
        return json.ok(
            clients.scheduleService.listPlans(
                ListPlansRequest.newBuilder().setRestaurantId(Params.uuid(restaurantId, "restaurantId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/schedule/plans")
    suspend fun upsertPlan(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("schedule:write:template", restaurantId)
        return json.ok(
            clients.scheduleService.upsertPlan(
                json
                    .parse(body, UpsertPlanRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/schedule/plans/{planId}/rules")
    suspend fun upsertRule(
        @PathVariable restaurantId: String,
        @PathVariable planId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("schedule:write:template", restaurantId)
        return json.ok(
            clients.scheduleService.upsertRule(
                json
                    .parse(body, UpsertRuleRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setPlanId(Params.uuid(planId, "planId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/schedule/rules/{ruleId}")
    suspend fun deleteRule(
        @PathVariable restaurantId: String,
        @PathVariable ruleId: String,
    ): ResponseEntity<String> {
        permissions.require("schedule:write:template", restaurantId)
        clients.scheduleService.deleteRule(
            DeleteRuleRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setId(Params.uuid(ruleId, "ruleId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    /** How long a table is held for a party of a given size. */
    @GetMapping("/schedule/turn-times")
    suspend fun turnTimes(
        @PathVariable restaurantId: String,
    ): ResponseEntity<String> {
        permissions.require("schedule:read", restaurantId)
        return json.ok(
            clients.scheduleService.getTurnTimes(
                GetTurnTimesRequest.newBuilder().setRestaurantId(Params.uuid(restaurantId, "restaurantId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/schedule/turn-times")
    suspend fun setTurnTimes(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("schedule:write:template", restaurantId)
        clients.scheduleService.setTurnTimes(
            json
                .parse(body, SetTurnTimesRequest.newBuilder())
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    // ---- the days the rules produce ---------------------------------------

    /** Public: the guest picking a date needs to know whether the place is even open. */
    @GetMapping("/days/{date}")
    suspend fun day(
        @PathVariable restaurantId: String,
        @PathVariable date: String,
    ): ResponseEntity<String> =
        json.ok(
            clients.scheduleService.getBusinessDay(
                GetBusinessDayRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setDate(Params.date(date))
                    .build(),
                currentCaller().metadata(),
            ),
        )

    @GetMapping("/days")
    suspend fun days(
        @PathVariable restaurantId: String,
        @RequestParam from: String,
        @RequestParam to: String,
    ): ResponseEntity<String> =
        json.ok(
            clients.scheduleService.listBusinessDays(
                ListBusinessDaysRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setFrom(Params.date(from, "from"))
                    .setTo(Params.date(to, "to"))
                    .build(),
                currentCaller().metadata(),
            ),
        )

    /** A special day: New Year's Eve with one long service and a different last seating. */
    @PostMapping("/days/{date}/override")
    suspend fun override(
        @PathVariable restaurantId: String,
        @PathVariable date: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("schedule:override:future", restaurantId)
        return json.ok(
            clients.scheduleService.overrideBusinessDay(
                json
                    .parse(body, OverrideBusinessDayRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setDate(Params.date(date))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Back to what the rules say about that day. */
    @DeleteMapping("/days/{date}/override")
    suspend fun resetDay(
        @PathVariable restaurantId: String,
        @PathVariable date: String,
    ): ResponseEntity<String> {
        permissions.require("schedule:override:future", restaurantId)
        return json.ok(
            clients.scheduleService.resetBusinessDay(
                ResetBusinessDayRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setDate(Params.date(date))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /**
     * Today only: the kitchen is out of gas, close at nine.
     *
     * A separate route from the override because it is a separate permission — the host on
     * the door can do this without being able to touch next month.
     */
    @PostMapping("/days/today")
    suspend fun editToday(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("schedule:write:today", restaurantId)
        return json.ok(
            clients.scheduleService.editToday(
                json
                    .parse(body, EditTodayRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /**
     * What the rules, or a change to them that has not been saved, would do to each day.
     *
     * It says which days somebody has edited by hand, because those stay as they are.
     */
    @PostMapping("/schedule/preview")
    suspend fun preview(
        @PathVariable restaurantId: String,
        @RequestBody(required = false) body: String?,
    ): ResponseEntity<String> {
        permissions.require("schedule:read", restaurantId)
        return json.ok(
            clients.scheduleService.previewDays(
                json
                    .parse(body, PreviewDaysRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/schedule/materialize")
    suspend fun materialize(
        @PathVariable restaurantId: String,
        @RequestParam(defaultValue = "30") days: Int,
    ): ResponseEntity<String> {
        permissions.require("schedule:write:template", restaurantId)
        return json.ok(
            clients.scheduleService.materialize(
                MaterializeRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setDays(days)
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }
}
