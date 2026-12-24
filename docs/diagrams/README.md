# Diagrams

Mermaid sources, rendered from the system as it was actually built rather than as it was
first drawn. Anything here that stops matching the code is a bug in this directory.

```bash
scripts/render-diagrams.sh                 # every diagram to docs/diagrams/out/*.svg
scripts/render-diagrams.sh --check         # parse only; what CI runs
```

`erDiagram` accepts no comments, so the notes that belong with the entity diagrams live
here instead of inside them.

| File | What it shows |
|---|---|
| [`01-context.mmd`](01-context.mmd) | Who uses the system, and the one thing outside it (SMTP). |
| [`02-containers.mmd`](02-containers.mmd) | What runs: the SPA, the reactive gateway, six services, and the four stores. Follow the outbox arrow — every write lands in PostgreSQL and an outbox row in one transaction, and everything downstream is fed from Kafka. |
| [`03-booking-sequence.mmd`](03-booking-sequence.mmd) | Booking a table, including the three-tier availability read, the 90-second hold, the exclusion constraint that makes a double booking impossible, and the outbox that carries the result to a floor screen that was already open. |
| [`04-schedule-resolution.mmd`](04-schedule-resolution.mmd) | How a date becomes opening hours. New Year's Eve is not a special case in the code: it is a `DATE` rule that outranks the weekly one. |
| [`05-erd-reservation.mmd`](05-erd-reservation.mmd) | reservation-service. |
| [`06-erd-restaurant.mmd`](06-erd-restaurant.mmd) | restaurant-service. |
| [`07-erd-ordering.mmd`](07-erd-ordering.mmd) | ordering-service. |

## reservation-service

`table_occupancy` is the load-bearing table. Everything that can hold a table — a reservation, a
walk-in, a block, maintenance — is a `tstzrange` over one **table unit**, and a single
exclusion constraint refuses any two active ranges that overlap on the same unit:

```sql
EXCLUDE USING gist (table_unit_id WITH =, period WITH &&) WHERE (state = 'ACTIVE')
```

No application locking and no advisory lock. Fifty concurrent bookings for one table produce
exactly one reservation. Bookings that leave the table to the system choose again when they lose
one, so thirty at once fill every table there is. The integration suite asserts both.

The `rep_*` tables are this service's own replica of what restaurant-service owns, kept by
consuming its events. They are read on every availability search and written only by the
consumer — which is why availability can be answered without a synchronous call to another
service.

## restaurant-service

Two ideas carry the schema.

**`table_unit` is the atom.** A table has one unit when whole and several when divided, and
everything downstream — occupancy, an assignment, a reservation — points at a unit rather
than a table. Merging two tables and dividing one become the same operation over the same
rows instead of two special cases that drift apart.

**`schedule_rule` is the only mechanism for opening hours.** `DAILY`, `WEEKLY`, `DATE` and
`DATE_RANGE` differ by a column and a priority. A special day needs no new code, no new
table and no new branch — which is what makes "New Year's Eve, one sitting at 20:00" a
thing a manager can do rather than a thing a developer has to ship.

Nothing is deleted. A retired table, a deactivated staff member and an archived plan all
keep their rows, because last year's reservation still names them.

## ordering-service

Two rules shape it.

**Nothing that has been charged for is ever mutated.** A price is a row with a validity
range rather than a column that gets overwritten, and an order line snapshots the name, unit
price and tax percent it was sold at. A receipt from last month still adds up after the item
was renamed, repriced and retired.

**Receipt numbers are gapless, because the law requires it.** `document_sequence` is a
single row taken with `SELECT … FOR UPDATE` — the one place in this system that is
deliberately serial. Twelve tills settling at once produce 1..12 with no gaps, which is also
in the integration suite.
