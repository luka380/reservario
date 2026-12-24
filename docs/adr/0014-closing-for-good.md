# ADR-0014 — Closing for good asks who is still inside

**Status:** Accepted · 2026-12-24

## Context
Closing a restaurant for good cannot be undone. restaurant-service owns that decision, but it does not know whether somebody is sitting at a table or has a bill to pay: reservation-service and ordering-service do. An owner could close in the middle of an evening and be left with open bills at a restaurant that was in nobody's menu any more.

Services here learn from each other by events ([ADR-0006](0006-service-boundaries.md)). An event is too late for this: by the time it arrives somebody may have sat down.

## Decision
restaurant-service asks both before it closes, over gRPC and with the owner's own token.

1. `StopSeating` in reservation-service names the tables where somebody is sitting. When there are none it seats nobody for a minute, which is longer than the news of the closing needs to arrive.
2. `ListOpenSessions` in ordering-service names the tables whose bill is still open.
3. If there are any, the owner is told which, and `ResumeSeating` takes the first step back. Otherwise the restaurant closes.

When one of the two does not answer, the restaurant stays open.

Inside reservation-service, whoever adds a booking or seats a party holds the row of the restaurant for reading (`FOR SHARE`), and `StopSeating` and the news of the closing take it for themselves. This does not touch the claiming of tables, where the constraint decides alone ([ADR-0001](0001-range-based-occupancy.md)).

## Consequences
- A party that sits down in the same moment is either named or refused, and a booking made in the same moment is refused or cancelled with a message. `ClosingRestaurantIT` races both.
- This is the only call from one domain service to another, apart from the keys and permissions everybody reads from identity-service. It is made a few times in the life of a restaurant, and never for a guest.
- Should Kafka be down for longer than the minute, a party can still be seated at a closed restaurant. The floor and the till stay open to its staff, so they can pay and leave.
- A closed restaurant can be read by those who worked there: its history, its bookings and its receipts. Its room, hours and shifts can no longer be changed.

## Alternatives
- **Asking in the gateway** — anybody who calls the service directly would get around it.
- **A closing in steps, by events** — nothing would have to be called, but the owner would have to come back later to find out whether it worked.
