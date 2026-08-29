# ADR-0004 — One append-only timeline service

**Status:** Accepted · 2026-08-29 (supersedes the placement in §1 of the design spec)

## Context
The owner's headline requirement: an append-only log of everything, where *"a deleted table still shows who reserved it"*. Each service could keep its own history table, or one service could own the whole record.

Per-service history fragments the story: reconstructing an evening would mean merging five tables from five databases with no common ordering.

## Decision
A dedicated **timeline-service** consumes every domain topic and appends to a single immutable `timeline_event` table. Events carry **snapshots** — table label, area, guest name, server name, prices — so history stays readable after the entities change or retire. Immutability is enforced twice: the application role lacks `UPDATE`/`DELETE`/`TRUNCATE`, and a trigger raises if that privilege is ever granted.

## Consequences
- One query answers "what happened at this restaurant tonight", ordered, across every service.
- History is eventually consistent, but never lossy: events reach it through the transactional outbox, so a committed change cannot fail to be recorded.
- Consumption is idempotent on `event_id`; redelivery is a no-op.
- Storage grows monotonically. Monthly partitioning is a considered future step, not a present need; `seq` ordering makes it mechanical.
- Domain services stay free of history-keeping code — they emit events they were emitting anyway.
