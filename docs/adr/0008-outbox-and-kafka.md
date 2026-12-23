# ADR-0008 — Transactional outbox in front of Kafka

**Status:** Accepted · 2026-08-29

## Context
Every state change must also become an event: for the read-model projectors, the timeline, notifications and the live floor. Publishing to Kafka inside a database transaction is a dual write — the commit can succeed and the publish fail, or the reverse, and the system silently diverges.

## Decision
Services never publish directly. A state change writes its event to `outbox_event` **in the same transaction**. A publisher drains the table every 500 ms with `SELECT … FOR UPDATE SKIP LOCKED LIMIT 100` and publishes to Kafka, keyed by restaurant id. Consumers dedupe on `event_id`.

## Consequences
- No dual writes. If the transaction commits, the event will be delivered; if it rolls back, the event never existed.
- `SKIP LOCKED` lets several instances drain concurrently without coordination.
- Delivery is at-least-once, so **every consumer must be idempotent** — enforced by a `processed_event` table keyed on `event_id`. Exactly-once is not attempted, because it is not achievable this way and pretending otherwise hides bugs.
- Adds up to ~500 ms of publish latency. Irrelevant for projections; the live floor still feels instant.
- Rows that exhaust their retries land in `FAILED` with `last_error` and are surfaced by a health indicator and an admin requeue endpoint — the previous project left them stuck forever.

## Amendment · 2026-12-23
Counting attempts was wrong: an hour without Kafka used them up, and a row set aside while later ones went ahead broke the order events rely on. A row is now retried for as long as Kafka is away, and everything behind it waits. Only a row that can never be sent, because it is too large, lands in `FAILED`. There is therefore nothing to requeue, and no endpoint for it. Published rows are deleted after a week.
