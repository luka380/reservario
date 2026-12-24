# ADR-0001 — Range-based occupancy with a GiST exclusion constraint

**Status:** Accepted · 2026-08-29 · amended 2026-12-24 (how a table is claimed)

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
- Double booking is impossible, not merely unlikely. Two concurrent transactions cannot both commit; the loser is told `SLOT_TAKEN`, with alternatives.
- No application-level locking and no distributed lock is needed for correctness. Redis holds become pure UX.
- Reservation duration is a first-class fact (`turn_minutes`), not an implicit multiple of a slot length.
- Requires `btree_gist` for the `uuid WITH =` term.
- Availability is computed by an anti-join against ranges rather than a scan of free rows; the GiST index turns `&&` into an index probe.

## Claiming a table
A constraint of this kind is checked after the row is written. Two plain `INSERT`s for one table can both be written first, and then each waits for the other to finish: a deadlock, which PostgreSQL ends after a second by failing one of them. Bookings sent in the same moment, all for the best free table, met it often.

- A claim is `INSERT … ON CONFLICT ON CONSTRAINT ex_no_double_booking DO NOTHING`. The second then waits for the first and adds no row, which means `SLOT_TAKEN`. The constraint still decides.
- Several tables are always claimed in the same order.
- When the system chose the table, it chooses again after losing one. That is no retry for correctness: each round means that somebody else got a table, so it ends when none is left.
- Two hosts swapping the tables of two parties still wait for each other, in any order. The one PostgreSQL ends is started again, three times at most.
- At most four of the ten connections claim tables at once. The others stay free for whoever is only looking.

## Alternatives
- **Slot rows with a unique index** — the previous design. Rejected: cannot express free-form times, and multi-slot bookings need N rows kept consistent.
- **Application-level locking (Redis/`SELECT FOR UPDATE`)** — rejected: correctness would depend on an external system being up and on every code path remembering to lock.
- **Serializable isolation** — would work, but costs retries on the whole workload to solve one specific conflict the constraint solves precisely.
