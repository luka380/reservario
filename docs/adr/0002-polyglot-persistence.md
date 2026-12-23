# ADR-0002 — Postgres for truth, MongoDB for reads, Redis for speed

**Status:** Accepted · 2026-08-29

## Context
Answering *"what can a party of four book on 12 September?"* from the normalised schema joins schedule rules → business day → windows → areas → tables → units → occupancy → turn-time rules, once per candidate time. That is the join explosion the owner identified in the previous project, where the workaround — a JSON map of slots — was unindexable and slow to mutate.

## Decision
Three stores, three jobs.

- **PostgreSQL** holds the truth: normalised, constrained, migrated. Every write and every correctness rule lives here.
- **MongoDB** holds read-model documents built by projectors that consume the event stream. One document per restaurant-day answers the guest's question with a single read and no joins.
- **Redis** caches hot documents (120 s, event-invalidated), holds 90-second booking holds, the permission catalogue, JWKS, rate-limit counters and the SSE fan-out channel.

## Consequences
- Read paths are O(1) document fetches; write paths keep full relational integrity.
- Projections lag by well under a second. **A stale read can only offer a table that has just been taken** — it can never cause a double booking, because the write path re-validates against the exclusion constraint. The worst case is an honest "just taken, here are alternatives".
- Projections are disposable: a deterministic rebuild from Postgres is part of the design and is asserted by tests.
- Three data stores to run locally. Compose handles it; Mongo and Redis are small containers.
- Rejected simplification: JSONB projections inside Postgres. It would work, but the point of the exercise is that read-shaped data belongs in a read-shaped store, and the owner explicitly wanted the polyglot design.

## Amendment · 2026-12-23
Two parts of this were not built, because nothing needed them. MongoDB holds the availability day only: the list of bookings and the live floor are single indexed queries in PostgreSQL, and a second copy of them would only have been one more thing to keep right. Redis does not hold the permission catalogue or the keys, which each service keeps in memory, and it does not carry live events, which every gateway reads from Kafka itself.
