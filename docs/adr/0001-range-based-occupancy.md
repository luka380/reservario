# ADR-0001 — Range-based occupancy with a GiST exclusion constraint

**Status:** Accepted · 2026-08-29

## Context
A restaurant may offer fixed 30-minute seatings *or* let guests pick any time on a five-minute grid. Reservations have durations that depend on party size. Two guests must never end up at the same table at the same time.

The predecessor stored one row per `(table, slot_start)` with a unique index. That works only for fixed slots: free-form times would need a row per minute per table per day, and a reservation spanning 105 minutes has to touch every row it covers.

## Decision
Store **occupied intervals**, not slots:

```sql
period tstzrange NOT NULL,
EXCLUDE USING gist (table_unit_id WITH =, period WITH &&) WHERE (state = 'ACTIVE')
```

The database rejects any overlapping active occupancy. Fixed versus flexible times becomes a *presentation* concern decided by the schedule, not a storage concern.

## Consequences
- Double booking is impossible, not merely unlikely. Two concurrent transactions cannot both commit; the loser gets `23P01`, mapped to a `SLOT_TAKEN` domain error carrying alternatives.
- No application-level locking, no optimistic-retry loop, no distributed lock is needed for correctness. Redis holds become pure UX.
- Reservation duration is a first-class fact (`turn_minutes`), not an implicit multiple of a slot length.
- Requires `btree_gist` for the `uuid WITH =` term.
- Availability is computed by an anti-join against ranges rather than a scan of free rows; the GiST index turns `&&` into an index probe.

## Alternatives
- **Slot rows with a unique index** — the previous design. Rejected: cannot express free-form times, and multi-slot bookings need N rows kept consistent.
- **Application-level locking (Redis/`SELECT FOR UPDATE`)** — rejected: correctness would depend on an external system being up and on every code path remembering to lock.
- **Serializable isolation** — would work, but costs retries on the whole workload to solve one specific conflict the constraint solves precisely.
