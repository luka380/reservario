package com.reservario.gateway.web

import com.reservario.gateway.events.LiveEvents
import com.reservario.gateway.security.Permissions
import org.springframework.http.MediaType
import org.springframework.http.codec.ServerSentEvent
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import reactor.core.publisher.Flux
import java.time.Duration

/**
 * The live feed the floor view listens to.
 *
 * Server-sent events rather than websockets: the traffic only goes one way, and SSE
 * reconnects by itself when a phone comes back from a lock screen. Holding thousands of
 * these open is the reason this service is reactive — one event-loop thread can carry a
 * whole restaurant's screens, where a thread-per-connection model would need one each.
 */
@RestController
@RequestMapping("/api/restaurants/{restaurantId}/events")
class EventStreamController(
    private val events: LiveEvents,
    private val permissions: Permissions,
) {
    @GetMapping(produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    suspend fun stream(
        @PathVariable restaurantId: String,
    ): Flux<ServerSentEvent<Any>> {
        permissions.require("reservation:read", restaurantId)

        val live =
            events.forRestaurant(restaurantId).map { event ->
                ServerSentEvent
                    .builder<Any>()
                    .id(event.eventId)
                    .event(event.eventType)
                    .data(event)
                    .build()
            }

        // A proxy that sees nothing for a minute will close the connection, and the browser
        // will not notice until it tries to use it. A comment every twenty seconds keeps the
        // pipe visibly alive without pretending anything happened.
        val heartbeat =
            Flux
                .interval(HEARTBEAT, HEARTBEAT)
                .map<ServerSentEvent<Any>> { ServerSentEvent.builder<Any>().comment("ping").build() }

        return Flux.merge(live, heartbeat)
    }

    private companion object {
        val HEARTBEAT: Duration = Duration.ofSeconds(20)
    }
}
