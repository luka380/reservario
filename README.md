# Reservario

A restaurant reservation and service platform: guests book, hosts seat, servers order and settle, managers plan the week. Everything that happens is written to an append-only timeline that outlives the tables and menu items it describes.

Built as a study in three things that are genuinely hard in this domain — **flexible scheduling**, **tables that merge and divide**, and **history that never lies**.

|  |  |
|---|---|
| ![The guest site](docs/images/01-guest-landing.png) | ![Choosing a time](docs/images/02-booking-times.png) |
| The guest site. | Times grouped by service — the same plan gives weekday sittings and weekend free choice. |
| ![The floor](docs/images/03-floor.png) | ![The history](docs/images/05-timeline.png) |
| The host's floor, live over SSE. Dark, because a bright screen at nine in the evening is a light source pointed at the guests. | Every action as a sentence, built from the snapshot it happened with. |

*Screenshots are generated from the running system —
`SCREENSHOTS=1 npx playwright test e2e/screenshots.spec.ts --grep @screenshots`.*

## What makes it interesting

**Double booking is impossible, not unlikely.** Occupancy is stored as time ranges with a PostgreSQL GiST exclusion constraint:

```sql
EXCLUDE USING gist (table_unit_id WITH =, period WITH &&) WHERE (state = 'ACTIVE')
```

Two concurrent bookings for the same table cannot both commit. No application locking, no retry loops. It also means a restaurant can offer fixed 30-minute seatings *or* let guests pick any time on a five-minute grid — the storage does not care.

**Merge and divide are the same operation.** The atomic bookable thing is a `table_unit`, not a table. A party of nine occupies units from two tables; two couples occupy two units of one long table. One code path, one constraint, no special cases.

**Schedules that describe reality.** Rules repeat daily or weekly, or replace a single date. New Year's Eve with one 20:00 seating is a `DATE` rule at higher priority — not a different mechanism. Managers edit templates and future days; staff may adjust today, and only today.

**Reads without joins.** Answering *"what can four people book on 12 September?"* from the normalised schema means eight joins per candidate time. Instead, projectors consume the event stream into MongoDB day-documents cached in Redis — while PostgreSQL stays the sole source of truth. A stale read can only ever offer a table that was just taken; it can never cause a double booking.

**History that survives deletion.** Every event carries snapshots — table label, guest name, server, price. Retire table T12 next year and the record of who sat there still reads correctly. The timeline table is append-only by database privilege *and* by trigger.

## Architecture

```
React SPA → api-gateway (WebFlux: REST + SSE) → gRPC → identity · restaurant · reservation · ordering · timeline · notification
                                                      ↓ transactional outbox ↓
                                              Kafka (protobuf) → projectors → MongoDB / Redis
```

PostgreSQL (one database per service) is the truth. MongoDB holds read-model documents. Redis caches availability, holds seats for 90 seconds, counts rate limits and remembers idempotency keys.

The gateway is reactive and the services are not, on purpose: the gateway's load is thousands of idle SSE connections, and the services' correctness rests on transaction boundaries. [ADR-0010](docs/adr/0010-reactive-at-the-edge.md) explains the trade and what it would cost to move the line.

## Stack

Kotlin 2 · Spring Boot 3.5 · JDK 21 · Gradle (Kotlin DSL) · WebFlux + coroutines at the edge, Spring Data JDBC + Flyway behind it · gRPC + protobuf · Kafka · PostgreSQL 17 · MongoDB · Redis · React 18 + TypeScript + Vite · Docker Compose · Testcontainers

## Running it

```bash
docker compose -f deploy/docker-compose.yml --profile services up -d --build
node deploy/seed/seed.mjs               # a restaurant, a menu, staff and tonight's bookings
cd web && npm install && npm run dev    # http://localhost:5173
```

`node deploy/seed/reset.mjs` settles and closes every open table, so a demo — or the
end-to-end suite — starts from a room worth showing.

## Documentation

| Document | What it covers |
|---|---|
| [System design](docs/specs/2026-08-29-reservario-design.md) | Architecture, services, cross-cutting decisions, phases |
| [Database design](docs/specs/2026-08-29-database-design.md) | Every table, constraint and index, plus the read model |
| [API and events](docs/specs/2026-08-29-api-and-events.md) | gRPC contracts, event catalogue, REST surface, error model |
| [Web client](docs/specs/2026-08-29-web-client.md) | Routes, screens, auth handling, realtime |
| [Decision records](docs/adr/) | Why ranges, why polyglot persistence, why a replica, why one vertical, why the edge is reactive |
| [Diagrams](docs/diagrams/) | C4 context and containers, the booking sequence, schedule resolution, an ERD per service |
| [Operations](docs/OPERATIONS.md) | Rebuilding a projection, requeuing an outbox row, rotating keys, revoking a session |
| [The demo](docs/PRESENTATION.md) | Twelve minutes, five things worth showing, with the exact commands |

## Status

Phases 0–8 complete: the six services, the reactive gateway and the web client all run
together, with 419 backend tests, 19 client tests and 8 end-to-end flows against the live
stack. What remains is Phase 9 — seed polish, the visual design pass, and the presentation.

```bash
docker compose -f deploy/docker-compose.yml --profile services up -d --build
node deploy/seed/seed.mjs        # a restaurant, a menu, staff and tonight's bookings
cd web && npm install && npm run dev
```

Sign in as `vlasnik@reservario.rs` (owner), `menadzer@` (manager), `domacin@` (host) or
`konobar@` (server); the seed prints the passwords.
