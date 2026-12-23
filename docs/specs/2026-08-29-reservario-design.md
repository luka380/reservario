# Reservario — System Design

**Date:** 2026-08-29
**Status:** Approved (sections 1–3 reviewed and accepted by the owner)
**Owner:** lukasavic
**Companion specs:** [database-design](2026-08-29-database-design.md) · [api-and-events](2026-08-29-api-and-events.md) · [web-client](2026-08-29-web-client.md)
**Decision records:** [`docs/adr/`](../adr/)

---

## 0. Where the finished system differs

This is the design as it was approved. The system was built to it, except here:

- MongoDB holds availability by day and the menu. The list of bookings and the live floor are indexed queries in PostgreSQL ([ADR-0002](../adr/0002-polyglot-persistence.md)).
- The permission catalogue and the public keys are kept in each service's memory, not in Redis ([ADR-0003](../adr/0003-roles-in-token.md)).
- `Idempotency-Key` is honoured at the gateway, in Redis, on every `POST`, and required on none. The services have no table of keys: what must not happen twice is refused by constraints.
- Every gateway instance reads Kafka itself, so live events are not passed around through Redis.
- E-mails with a sign-in link are sent directly and never become an event ([ADR-0011](../adr/0011-account-emails.md)).
- Changing what a role may do takes a migration. Giving people roles does not.
- A restaurant can be opened by anybody with a confirmed e-mail address, who becomes its owner.
- Restaurants, dishes and messages are in Serbian as typed; the interface, errors and e-mails are in Serbian and English.

## 1. What Reservario is

A restaurant reservation and service platform. Guests book tables; hosts seat them; servers take orders and settle bills; managers shape the week with schedules, staff assignments and menus. Everything that happens is written to an append-only timeline that outlives the entities it describes.

Three properties drive the entire design:

1. **Scheduling flexibility.** A restaurant may offer fixed 30-minute seatings, or let guests pick any time on a 5-minute grid. Opening hours may repeat daily, repeat weekly, or be replaced for a single special date. Managers plan ahead; staff adjust today.
2. **Physical flexibility.** Tables merge for a party of nine and divide for two couples on one long table — without either becoming a special case in the code.
3. **Durable history.** Retiring a table must never erase the record of who sat at it. Raising a price must never alter yesterday's receipt.

## 2. Scope

**In scope:** restaurants only — one vertical, modelled deeply. Identity with granular permissions, floor plan, staff and shifts, schedules, availability, reservations, seating, merge/divide, table sessions, menu with versioned prices, orders, discounts, split bills, payments, receipts, notifications, the timeline, and a web client for guests, staff and managers.

**Explicitly out of scope:** gyms, events, memberships and any other vertical (a separate project may reuse these patterns, but no `kind` discriminator enters this schema); online card payment processing; fiscalisation with a tax authority; delivery and takeaway; inventory and stock; payroll; native mobile apps; multi-region deployment.

## 3. What the previous project taught us

The predecessor (`../SK`) is reference material, not a base. It is not imported, forked, or migrated.

**Ideas kept:**
- A dedicated availability structure instead of scanning JSON blobs.
- Schedule templates materialised into concrete days ahead of time.
- "Staff may edit today, managers may edit the template or a specific future day."
- Append-only audit history, transactional outbox, idempotency keys on creates.
- gRPC + protobuf between services, REST/JSON at the edge for the browser.

**Mistakes not repeated:**

| Previous | Reservario |
|---|---|
| `ddl-auto=create` wiped the database on every restart | Flyway migrations, `validate` on boot |
| Passwords compared as plaintext | Argon2id hashes in a separable `credential` table |
| Services trusted an `x-user-id` header from the gateway | Every service verifies the JWT itself via JWKS |
| Access token in `localStorage` | Access token in memory, refresh token in an httpOnly cookie |
| One row per `(table, slot_start)` — impossible for free-form times | `tstzrange` occupancy with a GiST exclusion constraint |
| Domain diluted across restaurants, gyms, events, memberships | One vertical, modelled properly |
| Zero tests | Domain unit tests + Testcontainers integration tests + a concurrency test |
| A frontend that could not log in because the response shape was wrong | Contract-first: protobuf is the single source of API truth |

## 4. Architecture

```mermaid
flowchart TB
    subgraph Client
        WEB["Web client — React + TS<br/>guest · staff · manager"]
    end
    subgraph Edge
        GW["api-gateway :8080<br/>REST/JSON · SSE · JWT verify<br/>permission pre-check · rate limit · idempotency"]
    end
    subgraph Services["Domain services — gRPC / protobuf"]
        ID["identity-service :9101"]
        RS["restaurant-service :9102"]
        RV["reservation-service :9103"]
        OR["ordering-service :9104"]
        TL["timeline-service :9105"]
        NT["notification-service :9106"]
    end
    subgraph Data
        PG[("PostgreSQL<br/>one database per service")]
        MG[("MongoDB<br/>read-model documents")]
        RD[("Redis<br/>cache · holds · rate limit")]
        KF[["Kafka — protobuf domain events"]]
    end

    WEB -->|HTTPS| GW
    GW --> ID & RS & RV & OR & TL & NT
    ID & RS & RV & OR & TL & NT --> PG
    RV & OR --> MG
    GW & RV & ID --> RD
    ID & RS & RV & OR -->|outbox| KF
    KF --> RV & OR & TL & NT & GW
```

The gateway is the only public ingress, but it is **not** a trust boundary that can be bypassed: every service validates the access token independently, so reaching `reservation-service:9103` directly gains an attacker nothing.

## 5. Services

| Service | Owns | Stores |
|---|---|---|
| **identity-service** | users, credentials, roles, permissions, scoped assignments, refresh-token families, signing keys | `reservario_identity` |
| **restaurant-service** | restaurants, areas, tables, units, combinations, staff, shifts, assignments, schedule plans/rules/windows, business-day materialisation | `reservario_restaurant` |
| **reservation-service** | occupancy, reservations, guests, holds, availability projections | `reservario_reservation`, Mongo, Redis |
| **ordering-service** | menu, price lists, table sessions, orders, discounts, bills, payments, receipts | `reservario_ordering`, Mongo |
| **timeline-service** | the append-only history of everything | `reservario_timeline` |
| **notification-service** | in-app notifications and email, Serbian templates | `reservario_notification` |
| **api-gateway** | REST/JSON translation, SSE fan-out, edge security | Redis only |

### 5.1 Why reservation-service is split from restaurant-service

The exclusion constraint that prevents double booking must live in the same database as the occupancy rows, so reservation-service cannot query restaurant-service for tables at write time. It keeps a **read-only replica** of tables, units, combinations and business days, maintained from `restaurant.events.v1`.

The cost is stated plainly: a table created seconds ago may not be bookable for a moment. The benefit is that the highest-traffic paths — availability search and booking — scale, deploy and fail independently of restaurant administration. This is the one place in the system where eventual consistency is load-bearing, and [ADR-0006](../adr/0006-service-boundaries.md) records the reasoning.

### 5.2 Shared modules

```
contracts/                .proto files → generated Kotlin stubs; the single source of API truth
platform/core             ids, error model, business dates and time zones, shared settings
platform/grpc             server and client set-up, and interceptors for auth, correlation and errors
platform/security         token verification, permission evaluation
platform/identity-client  fetches the keys and the permission catalogue from identity-service
platform/messaging        the outbox, its publisher, and consumers that apply an event once
platform/events           writing and reading the event envelope
platform/testing          containers shared by the integration tests
build-logic/              convention plugins — a service build file is ~15 lines
```

## 6. Data architecture

Three stores, three jobs, no overlap.

**PostgreSQL is the truth.** Normalised, constrained, migrated by Flyway. Correctness lives here — foreign keys, check constraints, and above all the GiST exclusion constraint on `table_occupancy` that makes double booking impossible rather than unlikely.

**MongoDB is the read model.** Answering *"what can a party of four book on 12.09?"* from Postgres means joining schedule rules → business day → windows → areas → tables → units → occupancy → turn-time rules, once per candidate time. Instead a projector consumes the event stream and maintains one document per restaurant-day containing the resolved grid. One read, no joins.

**Redis is the accelerator.** Hot day-documents (120 s TTL, event-invalidated), 90-second booking holds, the role→permission catalogue, JWKS, rate-limit counters, idempotency records, and SSE fan-out.

**Why a stale read cannot corrupt anything:** projections lag by well under a second, and a stale availability document can only ever *offer a table that has just been taken*. The write path re-validates against Postgres, where the exclusion constraint is the final arbiter. The worst outcome is an honest "that table was just taken — here are three alternatives", which is how every real booking site behaves.

Full DDL, indexes and constraints: [database-design](2026-08-29-database-design.md).

## 7. Security model

- **Argon2id** password hashing, in a `credential` table separate from `user_account` so credentials can be rotated or replaced without touching identity.
- **Access token:** RS256 JWT, 10-minute TTL, carrying `sub`, `sid`, `name`, per-restaurant role scopes, and `perm_ver`. Roles — not permissions — are in the token; services resolve roles to permissions through a Redis-cached catalogue, so a demotion takes effect on the next request instead of after 10 minutes.
- **Refresh token:** opaque 256-bit value, stored SHA-256-hashed, **rotated on every use with family reuse-detection** — replaying a spent token revokes the whole family.
- **Delivery:** refresh token in an `httpOnly; Secure; SameSite=Strict` cookie scoped to `/api/auth`; access token in memory only. No tokens in `localStorage`.
- **Authorisation** is data, not code: ~30 permission keys, roles as bundles, assignments scoped `GLOBAL` or `RESTAURANT`. The same person can be a manager at one restaurant and a server at another.
- **Defence in depth:** the gateway pre-checks permissions to fail fast; every service re-checks them because it does not trust its caller.
- **Secrets** come from the environment. Nothing real is committed — `.env.example` holds placeholders only.

## 8. Cross-cutting decisions

| Concern | Decision |
|---|---|
| Dual writes | Forbidden. Every state change and its event commit together via the **outbox**; a publisher drains it with `FOR UPDATE SKIP LOCKED`. |
| Duplicate submits | `Idempotency-Key` on every create, recorded with a TTL sweeper so the table cannot grow without bound. |
| Event delivery | At-least-once with idempotent consumers keyed on event UUID. Exactly-once is not attempted. |
| Tracing | One correlation id: browser → REST → gRPC metadata → Kafka headers → log MDC. |
| Errors | One domain error model; gRPC `Status` internally, RFC 9457 Problem Details at the edge. |
| Schema | Flyway everywhere, `validate` on boot, `ddl-auto` permanently off. |
| Time | Instants stored UTC; business dates are restaurant-local; every restaurant carries an IANA timezone; slot generation is DST-aware. |
| Money | `numeric(12,2)` plus an ISO-4217 currency code. Never floating point. Default RSD. |
| Observability | Structured JSON logs, Micrometer, `/actuator/prometheus`, liveness and readiness probes. |
| Tests | Pure-Kotlin domain tests; Testcontainers integration tests against real Postgres/Mongo/Redis/Kafka; a concurrency test that fires 50 simultaneous bookings at one table and asserts exactly one wins. |
| CI | GitHub Actions: ktlint, detekt, build, test, docker build. |

## 9. Technology

| Layer | Choice | Why |
|---|---|---|
| Language | Kotlin 2.x | Null safety, data classes, coroutines; the owner's target for this project |
| Runtime | JDK 21 LTS, provisioned by the Gradle toolchain | The build must not depend on the JDK that happens to be installed |
| Framework | Spring Boot 4.x, virtual threads enabled | Mature, familiar to reviewers |
| Build | Gradle 9 with Kotlin DSL + convention plugins | Multi-module monorepo without copy-pasted build files |
| Persistence | **Spring Data JDBC + `JdbcClient`** | Immutable Kotlin aggregates, explicit SQL for ranges, exclusions and `SKIP LOCKED`; no lazy-loading surprises, no codegen step. See [ADR-0005](../adr/0005-persistence-spring-data-jdbc.md) |
| Migrations | Flyway | Versioned, reviewable, reversible-by-forward-fix |
| Sync transport | gRPC + protobuf, Kotlin coroutine stubs | Contract-first, typed, fast |
| Async transport | Kafka (KRaft, single broker in dev), protobuf payloads | Replayable log; a projection can be rebuilt by resetting an offset |
| Read model | MongoDB | Document-shaped answers to document-shaped questions |
| Cache | Redis | Cache, holds, rate limits, pub/sub |
| Web | React 19 + TypeScript + Vite, TanStack Query, Zustand | Familiar, fast, no framework lock-in |
| Local run | Docker Compose | One command from clone to demo |

## 10. Repository layout

```
reservario/
├── build-logic/            convention plugins
├── contracts/              .proto — the API source of truth
├── platform/               core · grpc · security · identity-client · messaging · events · testing
├── services/               identity · restaurant · reservation · ordering · timeline · notification · api-gateway
├── web/                    React SPA
├── deploy/                 docker-compose, Dockerfiles, db init, .env.example
├── docs/                   specs · adr · plans · diagrams
└── README.md
```

## 11. Delivery phases

Each phase ends with something demonstrable and a green build.

| Phase | Outcome |
|---|---|
| 0 | Repository skeleton: Gradle, convention plugins, Docker Compose, CI |
| 1 | Contracts + platform modules — protobuf, error model, interceptors, outbox, test fixtures |
| 2 | identity-service — registration, login, refresh rotation, roles, permissions, JWKS |
| 3 | restaurant-service — floor plan, tables, units, combinations, staff, schedules, materialisation |
| 4 | reservation-service — replica, occupancy, availability search, booking, merge/divide, holds |
| 5 | timeline-service + notification-service — the history and the guest-facing messages |
| 6 | ordering-service — menu, sessions, orders, discounts, split bills, payments, receipts |
| 7 | api-gateway — REST surface, SSE, rate limiting, idempotency |
| 8 | Web client — guest booking, staff floor and POS, manager console |
| 9 | Seed data, demo script, visual design pass, documentation, presentation material |

## 12. Risks

| Risk | Mitigation |
|---|---|
| Scope is large for one person | Phases are independently demonstrable; POS can ship last without blocking the rest |
| Eventual consistency confuses a reviewer | One narrow, documented window (the table replica); the correctness argument in §6 is in the README |
| Seven services on a laptop | One Postgres container with seven databases; services are small; Compose profile to run a subset |
| Availability projector drift | Deterministic rebuild from Postgres, which an operator can start ([Operations](../OPERATIONS.md)); asserted in tests |
| Kafka adds operational weight | KRaft single broker, no schema registry — protobuf classes are generated from `contracts/` |
| Timezone and DST bugs | Business-date arithmetic isolated in `platform/core` with dedicated tests around the DST boundary |

## 13. Glossary

| Term | Meaning |
|---|---|
| **table_unit** | The atomic bookable piece of a table. Every table has at least one; a divisible table has several. Occupancy is recorded per unit — which makes merge and divide the same operation. |
| **combination** | A pre-approved merge (`T5+T6`) with its own capacity, because two four-tops seat more than 4+4. |
| **business day** | A restaurant-local date resolved from the schedule rules; a materialised row, not a computation. |
| **service window** | A named block within a business day — *Ručak*, *Večera* — with its own slot mode and pacing cap. |
| **turn time** | How long a party of a given size occupies a table; determines the end of the booked range. |
| **table session** | The life of a seated party: opened at seating, carries orders, closed when paid. |
| **timeline** | The append-only, snapshot-carrying record of everything that happened. |
