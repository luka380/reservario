package com.reservario.gateway.web

import com.reservario.gateway.events.FeedHealth
import com.reservario.gateway.events.LiveEvents
import com.reservario.gateway.security.EndedSessions
import com.reservario.gateway.security.Permissions
import com.reservario.gateway.security.requireCaller
import com.reservario.platform.security.JwtVerifier
import org.springframework.http.MediaType
import org.springframework.http.codec.ServerSentEvent
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * What the floor listens to. Server-sent events rather than websockets: the traffic goes one way,
 * and the browser reconnects by itself.
 */
@RestController
@RequestMapping("/api/restaurants/{restaurantId}/events")
class EventStreamController(
    private val events: LiveEvents,
    private val feed: FeedHealth,
    private val permissions: Permissions,
    private val endedSessions: EndedSessions,
    private val clock: Clock,
) {
    @GetMapping(produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    suspend fun stream(
        @PathVariable restaurantId: String,
    ): Flux<ServerSentEvent<Any>> {
        permissions.require("reservation:read", restaurantId)
        val caller = requireCaller()
        val until = Duration.between(Instant.now(clock), caller.expiresAt.plus(JwtVerifier.LEEWAY)).coerceAtLeast(Duration.ZERO)
        val over = Flux.merge(Mono.delay(until), endedSessions.of(caller.subject))

        val live =
            events.forRestaurant(restaurantId).map { event ->
                ServerSentEvent
                    .builder<Any>()
                    .id(event.eventId)
                    .event(event.eventType)
                    .data(event)
                    .build()
            }

        // The connection to the page can be perfect while nothing arrives here to be sent on it.
        val health =
            feed.changes().map<ServerSentEvent<Any>> { live ->
                ServerSentEvent
                    .builder<Any>()
                    .event(FEED)
                    .data(mapOf("live" to live))
                    .build()
            }

        // A proxy that sees nothing for a minute will close the connection, and the browser
        // will not notice until it tries to use it. A comment every twenty seconds keeps the
        // pipe visibly alive without pretending anything happened.
        val heartbeat =
            Flux
                .interval(HEARTBEAT, HEARTBEAT)
                .map<ServerSentEvent<Any>> { ServerSentEvent.builder<Any>().comment("ping").build() }

        // One comment straight away so the response commits and the browser's onopen fires.
        // Without it nothing is written until something actually happens in the restaurant,
        // and a client cannot tell an open stream from one that never connected.
        val open = Flux.just(ServerSentEvent.builder<Any>().comment("connected").build())

        // merge, not concat: all of them are subscribed at once, so an event that lands while
        // the greeting is being written is still delivered.
        //
        // It ends when the token does, so that somebody who has lost their role does not go on
        // watching. The page comes back with a new token.
        return Flux.merge(open, live, health, heartbeat).takeUntilOther(over)
    }

    private companion object {
        val HEARTBEAT: Duration = Duration.ofSeconds(20)
        const val FEED = "feed"
    }
}
