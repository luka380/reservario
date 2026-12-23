package com.reservario.gateway.web

import com.reservario.contracts.common.v1.PageRequest
import com.reservario.contracts.timeline.v1.GetRestaurantTimelineRequest
import com.reservario.contracts.timeline.v1.GetStreamRequest
import com.reservario.contracts.timeline.v1.SearchTimelineRequest
import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.security.Permissions
import com.reservario.gateway.security.currentCaller
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The append-only history.
 *
 * Every entry carries a snapshot of what it described, so a reservation on a table that was
 * taken out of service last year still reads as "Marko, table 12, four people" rather than
 * a dangling id. That is the property the whole log exists for.
 */
@RestController
@RequestMapping("/api")
class TimelineController(
    private val clients: ServiceClients,
    private val json: ProtoJson,
    private val permissions: Permissions,
) {
    @GetMapping("/restaurants/{restaurantId}/timeline")
    suspend fun restaurantTimeline(
        @PathVariable restaurantId: String,
        @RequestParam(required = false) from: String?,
        @RequestParam(required = false) to: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<String> {
        permissions.require("timeline:read", restaurantId)
        val request =
            GetRestaurantTimelineRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setPage(PageRequest.newBuilder().setSize(size).setCursor(cursor.orEmpty()))
        Params.instant(from, "from")?.let { request.from = it }
        Params.instant(to, "to")?.let { request.to = it }
        return json.ok(clients.timelineService.getRestaurantTimeline(request.build(), currentCaller().metadata()))
    }

    /** One thing's whole life: a reservation from booking to bill, or a table's years. */
    @GetMapping("/restaurants/{restaurantId}/timeline/{streamType}/{streamId}")
    suspend fun stream(
        @PathVariable restaurantId: String,
        @PathVariable streamType: String,
        @PathVariable streamId: String,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "100") size: Int,
    ): ResponseEntity<String> {
        permissions.require("timeline:read", restaurantId)
        return json.ok(
            clients.timelineService.getStream(
                GetStreamRequest
                    .newBuilder()
                    .setStreamType(streamType.uppercase())
                    .setStreamId(Params.uuid(streamId, "streamId"))
                    .setPage(PageRequest.newBuilder().setSize(size).setCursor(cursor.orEmpty()))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @GetMapping("/restaurants/{restaurantId}/timeline/search")
    suspend fun search(
        @PathVariable restaurantId: String,
        @RequestParam(required = false) actorUserId: String?,
        @RequestParam(required = false) eventType: String?,
        @RequestParam(required = false) streamType: String?,
        @RequestParam(required = false) text: String?,
        @RequestParam(required = false) from: String?,
        @RequestParam(required = false) to: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<String> {
        permissions.require("timeline:read", restaurantId)
        val request =
            SearchTimelineRequest
                .newBuilder()
                .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                .setEventType(eventType.orEmpty())
                .setText(text.orEmpty())
                .setStreamType(streamType.orEmpty().uppercase())
                .setPage(PageRequest.newBuilder().setSize(size).setCursor(cursor.orEmpty()))
        actorUserId?.takeIf(String::isNotBlank)?.let { request.actorUserId = Params.uuid(it, "actorUserId") }
        Params.instant(from, "from")?.let { request.from = it }
        Params.instant(to, "to")?.let { request.to = it }
        return json.ok(clients.timelineService.search(request.build(), currentCaller().metadata()))
    }
}
