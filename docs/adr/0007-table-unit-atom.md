# ADR-0007 — `table_unit` as the atomic bookable entity

**Status:** Accepted · 2026-08-29

## Context
Tables merge for large parties and divide for small ones. Modelling "reservation → table" makes both cases special: a merge needs a join table plus rules about which tables may combine, and a divide needs a concept the schema does not have — half a table.

## Decision
The atom is **`table_unit`**, not `dining_table`. Every table has at least one unit; a divisible table has several (`A`, `B`). Occupancy, assignment and reservation links all reference units. `table_combination` records pre-approved merges with their own capacity, because two four-tops pushed together seat 8–10, not 8.

## Consequences

| Situation | Representation |
|---|---|
| Party of 4 at one table | one occupancy row on `T12/whole` |
| Party of 9 across two tables | two rows, one reservation |
| Two couples on a divisible 12-top | two rows on `T20/A` and `T20/B`, two reservations |
| Table out for maintenance | one row, `kind = 'BLOCK'` |

- Merge, divide and the ordinary case share one code path and one constraint. No branching.
- Capacity is `sum(unit.seats)`, overridden by the combination's declared capacity when a known combination is used.
- Cost: one level of indirection over the intuitive "reservation → table". Mitigated by always carrying `table_label` snapshots into events, projections and the timeline, so humans never see unit ids.
