# Reservario — the demo

Twelve minutes, five things worth showing, and the exact commands. Everything below has been
run; nothing is improvised on the day.

**Before you start**

```bash
./scripts/demo.sh        # builds, waits for health, seeds, prints the logins
cd web && npm run dev    # http://localhost:5173
```

Between runs, `make reset` settles and closes the open tables so the room starts clean.

| Who | Email | Password |
|---|---|---|
| Owner + admin | `vlasnik@reservario.rs` | `Vlasnik-lozinka-2026` |
| Manager | `menadzer@reservario.rs` | `Menadzer-lozinka-2026` |
| Host | `domacin@reservario.rs` | `Domacin-lozinka-2026` |
| Server | `konobar@reservario.rs` | `Konobar-lozinka-2026` |
| Guest | `gost@example.com` | `Gost-lozinka-2026` |

Have two browser windows open side by side: the guest site on the left, the host's floor on
the right. Most of the demo is about them agreeing with each other without anyone pressing
refresh.

---

## 1 · A double booking is impossible, not unlikely (3 min)

**The claim.** Two people book the last table at the same instant. Exactly one wins, and no
application code arbitrates it.

**Show the constraint first**, so the rest is not magic:

```bash
docker compose -f deploy/docker-compose.yml exec postgres \
  psql -U reservario_app -d reservario_reservation -c "\d occupancy" | grep -A2 EXCLUDE
```

```
"ex_no_double_booking" EXCLUDE USING gist (table_unit_id WITH =, period WITH &&)
    WHERE (state = 'ACTIVE'::text)
```

> One line of DDL. Two active ranges cannot overlap on the same table unit. There is no lock,
> no `SELECT … FOR UPDATE`, no retry loop, and no way for the application to get it wrong —
> because the application is not the one deciding.

**Then race it.** The test is already written:

```bash
./gradlew :services:reservation-service:integrationTest --tests "*BookingConcurrencyIT*" --info \
  | grep -E "PASSED|concurrent"
```

> Fifty threads, one table, one instant. Forty-nine get `SLOT_TAKEN`; one gets a reservation.
> Against a real PostgreSQL in a container, not a mock.

**And show what the loser sees.** Book a table on the guest site, then try the same time
again in the other window:

> Not an error page. The server already computed the alternatives when it refused, and they
> come back in the problem document, so the guest gets other times to tap.

---

## 2 · Flexible schedules are one mechanism, not many (3 min)

**Sign in as the manager → `/uprava/tri-sesira/raspored`.**

One plan, three rules, and they read as sentences:

- *Pon, Uto, Sre, Čet, Pet* — Ručak 12:00–16:00 fixed 30-minute sittings, Večera 18:00–23:30
  fixed 15-minute sittings
- *Sub, Ned* — the same services, but **Slobodan izbor**: any quarter hour
- *31.12.* — Doček 20:00–23:59, one sitting, priority 100

> Weekday sittings and weekend free choice differ by one field. New Year's Eve is not a
> special case in the code — it is a `DATE` rule that outranks the weekly one. A manager can
> add one; nobody has to ship anything.

**Show the preview.** Sixty days, each card naming the rule that won.

> And before anything is applied: *"Menja se 43 od 60 dana. 4 dana imaju ručnu izmenu i neće
> se promeniti."* Re-running the rules rewrites two months of calendar, and a manager should
> know how many — including the days a human edited, which materialisation steps around
> rather than overwrites.

**Then show the guest side of the same thing.** Open the booking flow and pick a Saturday,
then a Tuesday: the time chips change grid. Same restaurant, same plan, one field.

---

## 3 · The floor is live (2 min)

**Host's window → `/sala/tri-sesira`.** Green dot, *Uživo*.

Book a table in the guest window. Say nothing. Point at the host's screen.

> The booking went to reservation-service, into an outbox row in the same transaction as the
> reservation itself, out to Kafka when that transaction committed, into the gateway, down an
> SSE stream, and into a screen nobody touched. Under two seconds.

> The event does not patch the screen. It invalidates a query, and the screen refetches — so
> a dropped event costs a stale second instead of a wrong floor, and reconnecting needs no
> replay logic at all.

**Then join two tables.** Open a seated table, *Premesti*, and tap a second free one as well.
*Potvrdi*: the party now has both, and the floor shows it.

> The bookable atom is not a table, it is a `table_unit`. A party of nine occupies units from
> two tables; two couples occupy two units of one long table. Merging and dividing are the
> same operation on the same rows, which is why neither needs a special case.

---

## 4 · A service, from seating to receipt (3 min)

**Server's window.** Seat a party, open the bill.

- Tap **Pljeskavica**. *Dodaj* is greyed out: *Pečenje* requires a choice. Pick one; it
  enables.

  > The kitchen cannot cook a burger with no doneness, so the till will not send one. The
  > same rule is enforced by the service — the screen just says so first.

- Tap **Storniraj**. Greyed out, with a reason: *Za storniranje je potrebno ovlašćenje
  menadžera*.

  > Disabled with an explanation, not hidden. A server who cannot see the action assumes the
  > app is broken; one who sees why knows to ask a manager.

- Take cash. Type 1500 against a 1.120,00 bill: **Kusur 380,00 RSD**.

- **Izdaj račun.**

  > `2026-000001`. Gapless, because the law requires it — a single row taken with
  > `SELECT … FOR UPDATE`, the one deliberately serial thing in the system. Twelve tills
  > settling at once produce 1 to 12 with no gaps, and that is a test.

  > The receipt renders from the document frozen when the number was burned, never
  > recalculated. Change the price of the pljeskavica now and reprint: same receipt, to the
  > dinar. A reprint says COPY, because one that looks like an original can be presented
  > twice.

---

## 5 · History that outlives what it describes (2 min)

**Manager → `/uprava/tri-sesira/istorija`.**

> Every action, in order, as Serbian sentences:
>
> *Marko Petrović je smestio goste za S3 — rezervacija RSV-6Y86B*
> *Ana Jovanović je poručila Ćevapi, Srpska salata — 1.360,00 RSD*
> *Ana Jovanović je izdala račun 2026-000001 na 1.120,00 RSD*

**Now retire a table** — `/uprava/tri-sesira/sala`, select S3, retire it — and come back.

> The row still reads *"smestio goste za S3"*. The label was copied into the event when it
> happened, so the sentence does not depend on a row that may since have gone. Every event
> carries a snapshot for exactly this reason.

**And show that it cannot be rewritten:**

```bash
docker compose -f deploy/docker-compose.yml exec postgres \
  psql -U reservario_app -d reservario_timeline \
  -c "UPDATE timeline_event SET summary = 'nešto drugo' WHERE true;"
```

```
ERROR:  timeline_event is append-only (attempted UPDATE)
```

> A trigger *and* a `REVOKE`. Not a convention, not a code review rule — the database refuses.

---

## If someone asks

**"Why microservices for a restaurant?"**
Honestly: for one restaurant, they are not warranted, and the design says so. What they buy
here is that ordering can be down while people still book, that the timeline consumes
everything without any service knowing it exists, and that each service owns its own schema.
The seam I would defend is *reservation* versus *ordering*: one is about the future and the
other about right now, and they fail differently.

**"Why is the gateway reactive and nothing else is?"**
The gateway's load is thousands of idle SSE connections; the services' correctness rests on
transaction boundaries. R2DBC would mean rewriting the exclusion-constraint retry, the
`REQUIRES_NEW` security ledger and the locked receipt sequence to buy throughput a restaurant
does not need. [ADR-0010](adr/0010-reactive-at-the-edge.md).

**"Why MongoDB as well as PostgreSQL?"**
Answering *"what can four people book on 12 September?"* from the normalised schema is eight
joins per candidate time. The projection is one document per restaurant-day. PostgreSQL stays
the only source of truth, so a stale read can offer a table that was just taken but can never
cause a double booking — the constraint sees to that. [ADR-0002](adr/0002-polyglot-persistence.md).

**"What did you get wrong?"**
Plenty, and the plans record it. The ones worth admitting: a guest could not complete a
booking at all, because accepting the table the server had just offered required a staff
permission. A table would have settled for nothing it ordered, because the bill was created
before the order existed and never caught up. Both had passed every unit and integration test
in their service, and both were found in about a minute by opening the app and using it. That
is the lesson I would keep: tests that stop at a service boundary do not tell you the product
works.

**"How do you know it works?"**

```bash
make test    # 182 unit + 237 integration on the backend, 51 on the client, 8 end to end
```

Integration tests run against real PostgreSQL, MongoDB, Redis and Kafka in containers —
Testcontainers, not mocks — because the parts of this system worth testing are the parts a
mock would have to lie about.
