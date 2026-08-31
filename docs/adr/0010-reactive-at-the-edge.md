# ADR-0010 — Reactive at the edge, blocking in the services

**Status:** Accepted · 2026-08-31

## Context
The gateway holds a server-sent-events connection open for every screen in every restaurant — hosts, servers, the kitchen display, and any guest watching their booking. Those connections are idle almost all the time. Every other gateway request is a translation: verify a token, check a permission, make one gRPC call, render the reply. The gateway owns no data and no transactions.

The six domain services are the opposite. Their work is a transaction: `BookingService.book()` depends on where its transaction begins and ends, because a Postgres exclusion constraint aborts the transaction when it fires and the alternatives have to be computed after that transaction is over. `SecurityLedger` writes the lockout counter in a `REQUIRES_NEW` transaction so it survives the exception it accompanies. Receipt numbers are gapless because a `SELECT … FOR UPDATE` serialises them.

## Decision
The gateway is Spring WebFlux with Kotlin coroutines end to end: coroutine gRPC stubs, `suspend` handlers, `WebFilter` instead of servlet filters, reactive Redis, SSE from a Reactor sink fed by Kafka.

The six domain services stay on `spring-boot-starter-web` with Spring Data JDBC, running on virtual threads.

The convention plugin adds no web starter at all; each module names the one it wants, so the boundary is visible in the build files rather than implied.

## Consequences
- One event-loop thread carries a restaurant's worth of open SSE connections. A thread-per-connection gateway would need a thread each, and the connection count is the one number that scales with the number of screens rather than with traffic.
- Nothing on the gateway's request path may block. That has real cost: the gateway cannot reuse the services' `IdentityClient`, which fetches JWKS and the permission catalogue lazily with `runBlocking`. It has its own client that refreshes on a timer and answers every request from the last snapshot, at the price of a small staleness window after a key rotation.
- The services keep ordinary, debuggable transaction boundaries. Moving them to R2DBC would mean rewriting exactly the code the system's correctness rests on — the exclusion-constraint retry, the `REQUIRES_NEW` ledger, the locked document sequence — to buy throughput that a restaurant booking system does not need. Virtual threads already remove the "a thread per in-flight query" objection.
- Two styles in one repository is a genuine cost: a contributor has to know which side of the boundary they are on. The boundary is one module wide and the build files say so.
- If a service ever becomes connection-bound rather than transaction-bound, this decision is revisited for that service alone. Nothing here assumes all six move together.
