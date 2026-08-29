# ADR-0006 — Service boundaries, and why reservation-service keeps a replica

**Status:** Accepted · 2026-08-29

## Context
The exclusion constraint that prevents double booking must sit in the same database as the occupancy rows. But deciding whether a booking is legal also needs tables, units, combinations, opening hours and turn times — all owned by restaurant-service. A synchronous call at write time would put another service on the critical path of the constraint.

## Decision
Seven modules: identity, restaurant, reservation, ordering, timeline, notification, gateway. **reservation-service maintains a read-only replica** (`rep_*` tables) of restaurant data, fed by `restaurant.events.v1` and written only by the consumer.

## Consequences
- Booking is a single local transaction: read the replica, insert the reservation, insert occupancy, let the constraint decide, stash the outbox event, commit.
- The highest-traffic paths scale and fail independently of restaurant administration.
- **The cost, stated plainly:** a table created seconds ago may not be bookable for a moment. This is the one place where eventual consistency is load-bearing, and it is bounded by outbox poll (500 ms) plus consumer lag.
- Replica tables are prefixed `rep_` and are never written by request handlers, so ownership stays unambiguous.
- A replica rebuild is a topic replay from offset zero — no bespoke repair tooling.

## Alternatives
- **One "restaurant" service owning everything** — simplest and genuinely defensible, but collapses the microservice architecture the project is meant to demonstrate.
- **Synchronous gRPC call to restaurant-service inside the booking transaction** — couples availability latency and uptime to an administrative service, and still cannot enforce the constraint remotely.
