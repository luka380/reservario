# Reservario — Web Client

**Date:** 2026-08-29
**Status:** Approved
**Parent spec:** [system design](2026-08-29-reservario-design.md)

One application, three audiences, one permission system deciding what each person sees.

---

## 1. Stack

| Concern | Choice | Reason |
|---|---|---|
| Framework | React 19 + TypeScript, Vite | Familiar, fast HMR, no meta-framework needed for an SPA behind a gateway |
| Routing | React Router 7 with permission-gated route objects | Route definitions declare the permission they need |
| Server state | TanStack Query | Cache, refetch, optimistic updates, and SSE-driven invalidation |
| Client state | Zustand | Auth session, active restaurant, floor-view UI state |
| Forms | Controlled inputs, checked again by the server | The server has to decide anyway, and names the field |
| Types | Generated from `contracts/` protobuf | The client cannot disagree with the server about a shape |
| i18n | `react-i18next`, `sr` primary, `en` fallback | UI in Serbian; keys, code and comments in English |
| Dates | `date-fns-tz` | Every timestamp rendered in the restaurant's timezone, not the browser's |
| Styling | One stylesheet + design tokens | Colours only in `styles/tokens.css`, whose contrast a test checks |
| Tests | Vitest + Testing Library; Playwright for whole journeys | Opening a restaurant, booking, a service, management, accounts |

## 2. Areas and routes

```
/                                 landing, restaurant search
/r/:slug                          restaurant page: photos, menu, hours
/r/:slug/rezervacija              booking: date, party, time, details
/rezervacija/:code                a booking: check, change, cancel
/prijava, /registracija, /zaboravljena-lozinka, /nova-lozinka, /potvrda-emaila
/nalog, /moje-rezervacije, /moji-restorani, /moje-smene, /novi-restoran    [signed in]

/sala/:slug                       live floor                              [reservation:read]
/sala/:slug/rezervacije           the day's bookings                      [reservation:read]
/sala/:slug/gosti                 guest book                              [reservation:read]
/sala/:slug/sto/:sessionId        a table's order and bills               [order:create]
/sala/:slug/racuni                receipts                                [receipt:issue]
/sala/:slug/danas                 today's hours                           [schedule:write:today]

/uprava/:slug                     covers and takings                      [staff:read]
/uprava/:slug/raspored            plans, rules, special days, turn times  [schedule:write:template]
/uprava/:slug/sala                floor plan editor                       [floorplan:manage]
/uprava/:slug/jelovnik            menu, prices, extras, tax rates         [menu:manage]
/uprava/:slug/osoblje             staff, roles, sections, shifts          [staff:read]
/uprava/:slug/istorija            history, filterable                     [timeline:read]
/uprava/:slug/podesavanja         restaurant, photos, service charge      [restaurant:write]
```

A route renders only if the session holds the permission **for that restaurant**. The same account may see `/sala/tri-sesira` and `/uprava/dorcol/raspored` and nothing else. The server enforces the same rule; the client gate is convenience, not security.

## 3. The screens that carry the project

### 3.1 Guest booking flow (`/r/:slug/rezervacija`)

Four steps, one page, no reloads. Date and party size drive a single `GET /availability` call; the response is a list of offers already resolved by the server — the client never computes availability.

- Times render as chips grouped by service window (*Ručak*, *Večera*). `FIXED` restaurants show discrete times; `FLEXIBLE` restaurants show a finer grid with a "nearest available" hint.
- Choosing a time calls `HoldSlot` and starts a visible 90-second countdown. Expiry returns the guest to the time step with the list refreshed.
- An offer with `requiresMerge` is labelled *"Spajamo dva stola"* so the guest knows what they are getting.
- Submitting sends an `Idempotency-Key` generated once per attempt — not per retry, which was the previous project's bug.
- `SLOT_TAKEN` renders the alternatives from the error payload inline instead of a dead end.

### 3.2 Staff floor (`/sala/:slug`)

The screen a host lives on for eight hours. Tablet-first, high contrast, large touch targets.

- Tables drawn from the floor plan geometry, coloured by state: free, held, reserved-soon, seated, needs-bill, blocked.
- Live via SSE — a booking made on the guest site appears without a refresh.
- Tap a table → seat the next reservation, open a walk-in, block it, or jump to its session.
- **Merge:** select two or more tables → *Spoji* → creates one reservation across those units, matching a pre-approved combination when one exists.
- **Divide:** on a divisible table, its units render as two halves that can be occupied separately.
- A timeline rail across the top shows the next three hours of arrivals, so the host can see the shape of the evening.

### 3.3 Table session and POS (`/sala/:slug/sto/:sessionId`)

- Menu on the left, order on the right, running total pinned. Modifiers open as a sheet; required groups block adding until satisfied.
- Courses grouped with a *Fire* action per course.
- Void requires `order:void` — a server without it sees the action disabled with a reason, not hidden, so they know to ask a manager.
- **Split**: by item (drag lines onto bills), by share (halve a bottle), or evenly across N. Each bill settles independently.
- Payment: cash with change calculation, card, voucher. A receipt can be issued for each settled bill, and the table closed once all are.
- Receipt renders from `receipt.document` exactly as stored — a reprint is a reproduction, never a recalculation.

### 3.4 Schedule editor (`/uprava/:slug/raspored`)

The screen that makes the flexibility visible.

- Left: plans and their rules — *"Svaki dan"*, *"Ponedeljak–Petak"*, *"31.12."*. Adding a special day is one button, not a different mental model.
- Right: a 60-day calendar preview showing exactly which rule wins on each date, with overrides badged.
- Editing a rule shows a **diff before saving**: *"Menja se 43 od 60 dana. 4 dana imaju ručnu izmenu i neće se promeniti."*
- Today's row is editable inline by anyone with `schedule:write:today`, and that edit is marked so materialisation will not overwrite it.

### 3.5 Timeline (`/uprava/:slug/istorija`)

An append-only feed with filters for actor, event type, date range and entity. Entries render from their snapshots, so a row about a retired table still reads *"Marko je spojio stolove T5 i T6 za rezervaciju Petrović (6 osoba)"* years later. Every reservation, table and session detail page embeds the same component scoped to its own stream.

## 4. Auth handling

- Access token lives in a Zustand store **in memory only**. A page refresh calls `POST /api/auth/refresh`, which succeeds from the httpOnly cookie.
- A single Axios instance refreshes on 401 exactly once, queues concurrent requests behind that refresh, and redirects to login if it fails.
- No token in `localStorage`, so an XSS bug cannot walk away with a session.
- The client asks the gateway what the signed-in person may do at a restaurant. The answer is cached under their roles and the `perm_ver` of the token, so a new token with other roles asks again by itself. After a change of roles the gateway refuses the old token, and the client renews it.

## 5. Realtime

One `EventSource` per staff session, opened when a staff route mounts. Each event invalidates the matching TanStack Query keys rather than patching state by hand — the server stays the source of truth and reconnection needs no replay logic. A visible connection indicator distinguishes *live* from *reconnecting*.

## 6. Language and formatting

UI strings in Serbian (Latin script) under `src/i18n/sr.json`, with `en.json` as fallback and the key list asserted equal in a test. Currency formatted `sr-RS` (`4.860,00 RSD`), dates as `12.09.2026.`, times 24-hour. Timestamps are rendered in the **restaurant's** timezone with the zone shown when it differs from the browser's.

## 7. Accessibility and responsiveness

Keyboard reachable throughout, visible focus, labelled controls, live regions for toasts and floor updates, contrast checked against WCAG AA. Guest flow is mobile-first; staff screens are tablet-first (1024×768 landscape as the reference); manager screens assume a desktop.

## 8. How it looks

Colours, type, spacing and shadows are defined in `styles/tokens.css` and nowhere else, so a change of look is a change of that file. Guests get warm paper; the staff side is dark by default, because a bright tablet in a dim dining room shines at the guests. Both have a light and a dark theme, and a test checks the contrast of every pair of colours that meet on screen. The receipt has its own two colours and prints black on white.
