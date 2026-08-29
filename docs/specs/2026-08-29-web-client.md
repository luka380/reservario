# Reservario — Web Client

**Date:** 2026-08-29
**Status:** Approved — structure now, **visual design deliberately deferred to Phase 9** per the owner's instruction ("leave the design for last")
**Parent spec:** [system design](2026-08-29-reservario-design.md)

One application, three audiences, one permission system deciding what each person sees.

---

## 1. Stack

| Concern | Choice | Reason |
|---|---|---|
| Framework | React 18 + TypeScript, Vite | Familiar, fast HMR, no meta-framework needed for an SPA behind a gateway |
| Routing | React Router 6 with permission-gated route objects | Route definitions declare the permission they need |
| Server state | TanStack Query | Cache, refetch, optimistic updates, and SSE-driven invalidation |
| Client state | Zustand | Auth session, active restaurant, floor-view UI state |
| Forms | React Hook Form + Zod | Schemas derived from the generated API types |
| Types | Generated from `contracts/` protobuf | The client cannot disagree with the server about a shape |
| i18n | `react-i18next`, `sr` primary, `en` fallback | UI in Serbian; keys, code and comments in English |
| Dates | `date-fns-tz` | Every timestamp rendered in the restaurant's timezone, not the browser's |
| Styling | CSS modules + design tokens | Tokens are placeholders until Phase 9 |
| Tests | Vitest + Testing Library; Playwright for two end-to-end flows | Book-a-table and seat-then-settle |

## 2. Areas and routes

```
/                              landing, restaurant search
/r/:slug                       restaurant page — gallery, menu, availability
/r/:slug/book                  booking flow: date → party → time → details → confirm
/booking/:code                 guest-facing reservation status, modify, cancel
/me/reservations               my reservations                       [authenticated]

/staff                         redirect to the active restaurant's floor
/staff/:slug/floor             live floor plan — the default staff screen   [reservation:read]
/staff/:slug/reservations      day list, search, walk-in, seat, no-show     [reservation:read]
/staff/:slug/session/:id       table session — order, fire, split, pay      [order:create]
/staff/:slug/today             today's schedule adjustments                 [schedule:write:today]

/manage/:slug                  overview: covers, occupancy, revenue today   [report:view]
/manage/:slug/floorplan        drag-and-drop floor plan editor              [floorplan:manage]
/manage/:slug/schedule         plans, rules, special days, 60-day preview   [schedule:write:template]
/manage/:slug/staff            staff, sections, shifts, assignments         [staff:manage]
/manage/:slug/menu             menu, items, modifiers, price lists          [menu:manage]
/manage/:slug/timeline         the restaurant's full history, filterable    [timeline:read]
/manage/:slug/users            role assignment                              [user:manage]
```

A route renders only if the session holds the permission **for that restaurant**. The same account may see `/staff/tri-sesira/floor` and `/manage/dorcol/schedule` and nothing else. The server enforces the same rule; the client gate is convenience, not security.

## 3. The screens that carry the project

### 3.1 Guest booking flow (`/r/:slug/book`)

Four steps, one page, no reloads. Date and party size drive a single `GET /availability` call; the response is a list of offers already resolved by the server — the client never computes availability.

- Times render as chips grouped by service window (*Ručak*, *Večera*). `FIXED` restaurants show discrete times; `FLEXIBLE` restaurants show a finer grid with a "nearest available" hint.
- Choosing a time calls `HoldSlot` and starts a visible 90-second countdown. Expiry returns the guest to the time step with the list refreshed.
- An offer with `requiresMerge` is labelled *"Spajamo dva stola"* so the guest knows what they are getting.
- Submitting sends an `Idempotency-Key` generated once per attempt — not per retry, which was the previous project's bug.
- `SLOT_TAKEN` renders the alternatives from the error payload inline instead of a dead end.

### 3.2 Staff floor (`/staff/:slug/floor`)

The screen a host lives on for eight hours. Tablet-first, high contrast, large touch targets.

- Tables drawn from the floor plan geometry, coloured by state: free, held, reserved-soon, seated, needs-bill, blocked.
- Live via SSE — a booking made on the guest site appears without a refresh.
- Tap a table → seat the next reservation, open a walk-in, block it, or jump to its session.
- **Merge:** select two or more tables → *Spoji* → creates one reservation across those units, matching a pre-approved combination when one exists.
- **Divide:** on a divisible table, its units render as two halves that can be occupied separately.
- A timeline rail across the top shows the next three hours of arrivals, so the host can see the shape of the evening.

### 3.3 Table session and POS (`/staff/:slug/session/:id`)

- Menu on the left, order on the right, running total pinned. Modifiers open as a sheet; required groups block adding until satisfied.
- Courses grouped with a *Fire* action per course.
- Void requires `order:void` — a server without it sees the action disabled with a reason, not hidden, so they know to ask a manager.
- **Split**: by item (drag lines onto bills), by share (halve a bottle), or evenly across N. Each bill settles independently.
- Payment: cash with change calculation, card, voucher. Settling the last bill issues the receipt and closes the session.
- Receipt renders from `receipt.document` exactly as stored — a reprint is a reproduction, never a recalculation.

### 3.4 Schedule editor (`/manage/:slug/schedule`)

The screen that makes the flexibility visible.

- Left: plans and their rules — *"Svaki dan"*, *"Ponedeljak–Petak"*, *"31.12."*. Adding a special day is one button, not a different mental model.
- Right: a 60-day calendar preview showing exactly which rule wins on each date, with overrides badged.
- Editing a rule shows a **diff before saving**: *"Menja se 43 od 60 dana. 4 dana imaju ručnu izmenu i neće se promeniti."*
- Today's row is editable inline by anyone with `schedule:write:today`, and that edit is marked so materialisation will not overwrite it.

### 3.5 Timeline (`/manage/:slug/timeline`)

An append-only feed with filters for actor, event type, date range and entity. Entries render from their snapshots, so a row about a retired table still reads *"Marko je spojio stolove T5 i T6 za rezervaciju Petrović (6 osoba)"* years later. Every reservation, table and session detail page embeds the same component scoped to its own stream.

## 4. Auth handling

- Access token lives in a Zustand store **in memory only**. A page refresh calls `POST /api/auth/refresh`, which succeeds from the httpOnly cookie.
- A single Axios instance refreshes on 401 exactly once, queues concurrent requests behind that refresh, and redirects to login if it fails.
- No token in `localStorage`, so an XSS bug cannot walk away with a session.
- The `perm_ver` from the profile keys the client's permission cache; a mismatch on any response triggers a profile refetch.

## 5. Realtime

One `EventSource` per staff session, opened when a staff route mounts. Each event invalidates the matching TanStack Query keys rather than patching state by hand — the server stays the source of truth and reconnection needs no replay logic. A visible connection indicator distinguishes *live* from *reconnecting*.

## 6. Language and formatting

UI strings in Serbian (Latin script) under `src/i18n/sr.json`, with `en.json` as fallback and the key list asserted equal in a test. Currency formatted `sr-RS` (`4.860,00 RSD`), dates as `12.09.2026.`, times 24-hour. Timestamps are rendered in the **restaurant's** timezone with the zone shown when it differs from the browser's.

## 7. Accessibility and responsiveness

Keyboard reachable throughout, visible focus, labelled controls, live regions for toasts and floor updates, contrast checked against WCAG AA. Guest flow is mobile-first; staff screens are tablet-first (1024×768 landscape as the reference); manager screens assume a desktop.

## 8. Deferred to Phase 9

Colour palette, typography, spacing scale, iconography, illustration, motion, empty states, the landing page's visual identity, and the printable receipt layout. Until then the app uses neutral placeholder tokens defined in one file, so the design pass changes tokens and a handful of components rather than every screen.
