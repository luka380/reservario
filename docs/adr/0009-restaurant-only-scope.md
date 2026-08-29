# ADR-0009 — One vertical: restaurants

**Status:** Accepted · 2026-08-29

## Context
The predecessor generalised its domain to venues, resources and resource types so the same platform could run a gym, and added memberships and events on top. The result: every restaurant feature stayed shallow, the schema carried a `kind` discriminator plus JSONB attribute bags, and the demo story was hard to tell.

## Decision
Reservario models **restaurants only**, concretely. `restaurant`, `dining_area`, `dining_table`, `table_unit`, `menu_item`, `receipt`. No `kind` discriminator, no polymorphic resource layer, no attribute bags standing in for real columns.

## Consequences
- Columns mean something: `seats_max`, `combinable`, `divisible`, `course_no`, `turn_minutes`. Constraints can be written because the shape is known.
- Features go deep: merge and divide, pacing caps, split bills, gapless receipt numbering, server sections.
- Supporting a gym later means a new project reusing these patterns, not a flag in this schema. That is a deliberate trade, recorded here so it is not mistaken for an oversight.
- The scheduling engine (`schedule_plan` → `rule` → `service_window` → `business_day`) is generic enough to be lifted wholesale if that ever happens.
