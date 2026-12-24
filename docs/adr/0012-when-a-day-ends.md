# ADR-0012 — A day ends when its evening does

**Status:** Accepted · 2026-12-24

## Context
A kitchen that closes at one still takes money at half past twelve. By the calendar that is the next day, so the evening's takings lost their last tables, the overview showed zero, and the receipts moved to a new page while people were still paying. The floor and the bookings already stayed on the evening. Each screen had an answer of its own.

## Decision
`RestaurantClock.startOfBusiness` is the one rule, in the restaurant's time zone:

- a day begins at five in the morning;
- later, if the evening before is still open by the schedule;
- earlier, if the new day has already opened;
- at midnight on the first day a restaurant ever published, because there was no evening before it.

The takings, best sellers, receipts, history, floor, bookings and closing a day all use it. ordering-service follows the published days from Kafka into `rep_business_day` to know the hours. The web client has the same rule in `lib/dates.ts`, tested with the same cases.

A payment has no date of its own. The evening it belongs to is worked out from the moment it was taken, so correcting the hours of a day corrects its takings too.

## Consequences
- On the nights the clocks change a day is 23 or 25 hours long, and nothing is counted twice or left out: the days share their borders.
- A restaurant that never closes has its days cut at the border between two published ones.
- A receipt still prints the real date and time.
