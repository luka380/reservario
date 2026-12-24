# ADR-0013 — A bill is priced again only when what is on it changes

**Status:** Accepted · 2026-12-24

## Context
Bills were priced every time somebody looked. A discount in percent and a service charge are rounded, and the rounding is shared out among the parts of a divided bill so that they add up to the whole. Once one part had been paid it was left out of the next calculation, the others were rounded afresh, and people were charged a few hundredths more or less than they had been shown.

## Decision
Each bill stores what it was priced from: its lines, their quantities and prices, its discounts and its service charge. While that stays the same, so do its figures. When an order, a discount or a division changes something, the bills it touches are priced again, together.

Once somebody at a table has paid, its bills keep the service charge they were shown with. A new percentage counts from the next bill on.

## Consequences
- What is shown is what is charged, in whatever order the parts are paid. `PaidTableIT` checks it over random evenings: orders, discounts, service, 1 to 20 parts, part payments, refunds and voided dishes.
- A division cannot be redone once there is a payment, and a dish shared with somebody who has paid cannot be discounted on its own.
