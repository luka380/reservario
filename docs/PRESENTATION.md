# Reservario — the demo

Twelve minutes and five things worth showing.

**Before you start**

```bash
./scripts/demo.sh        # builds, waits for health, seeds, prints the sign-ins
cd web && npm run dev    # http://localhost:5173
```

Between runs, `make reset` settles and closes the open tables so the room starts empty.

| Who | E-mail |
|---|---|
| Owner | `vlasnik@reservario.rs` |
| Manager | `menadzer@reservario.rs` |
| Host | `domacin@reservario.rs` |
| Server | `konobar@reservario.rs` |
| Guest | `gost@example.com` |

`demo.sh` prints the passwords, which are for local demos only.

Open two browser windows side by side, one of them private: the guest site on the left, the
host's floor on the right.

---

## 1 · A double booking is impossible, not unlikely (3 min)

Two people book the last table at the same moment. One gets it, and no application code decides
which.

```bash
docker compose -f deploy/docker-compose.yml exec postgres \
  psql -U reservario_app -d reservario_reservation -c "\d table_occupancy" | grep EXCLUDE
```

```
"ex_no_double_booking" EXCLUDE USING gist (table_unit_id WITH =, period WITH &&) WHERE (state = 'ACTIVE'::text)
```

One line of DDL: two active ranges cannot overlap on the same table. The application takes no
lock, because it is not the one deciding. When it chose the table itself and somebody else got it
first, it chooses another, until nothing is free. A test races fifty bookings for one table, and
forty-nine are refused:

```bash
./gradlew :services:reservation-service:integrationTest --tests "*BookingConcurrencyIT*" --rerun
```

Whoever is slower is not shown an error page. The refusal comes with other times, and the guest
picks one with what they had typed still in place.

---

## 2 · Every kind of opening hours is one mechanism (3 min)

Sign in as the manager and open **Uprava → Radno vreme**.

One plan, three rules. On weekdays there are fixed sittings every half hour. At the weekend the
guest picks any quarter of an hour. New Year's Eve is a rule for one date, with one sitting,
which outranks the weekly one.

Change a rule. The calendar says how many days would change and which of them already have
bookings, and that days edited by hand stay as they are. Nothing reaches guests until it is
published.

Then pick a Saturday and a Tuesday on the guest site: the times differ in the same way.

---

## 3 · The floor is live (2 min)

The host's window, **Sala**, says *Uživo*. Book a table in the guest's window and watch the
other one.

The booking went into PostgreSQL together with its event, from there to Kafka, through the
gateway, and down an open connection. The event does not say what to draw, only that something
changed: the screen asks again. So a lost event costs a stale second and not a wrong floor.

Then seat the party at two tables: open the booking, *Premesti*, and pick another free table as
well. What gets booked is a part of a table, so joining two and dividing one are the same thing.

---

## 4 · A service, from seating to receipt (3 min)

As the server, open the table.

- *Pljeskavica* cannot be added before *Pečenje* is chosen. The service checks the same.
- *Storniraj* is there but switched off, and says who may do it.
- Divide the bill in three. The parts differ by one para at most and add up to the total,
  the discount and the ten percent for service included. Paying one does not move the others.
- Take part of it in cash. What is left is shown, change is worked out, and the table cannot be
  closed while anything is owed.
- **Izdaj račun**, then print it. The number has no gaps, because a single locked row hands them
  out. The receipt is stored as it was issued: change a price now and the copy still says what
  was paid, and that it is a copy.

---

## 5 · History that outlives what it describes (1 min)

As the manager, **Uprava → Istorija**: every action as a sentence.

Remove a table in **Uprava → Plan sale** and look again. The history still names it, because
every event carries the names and prices of its moment. Nor can it be rewritten:

```bash
docker compose -f deploy/docker-compose.yml exec postgres \
  psql -U reservario_app -d reservario_timeline \
  -c "UPDATE timeline_event SET summary = 'nešto drugo' WHERE true;"
```

```
ERROR:  timeline_event is append-only (attempted UPDATE)
```

---

## If someone asks

**"Why microservices for a restaurant?"**
For one restaurant they are not needed. Here they let people book while the till is down, and
let the history follow everything without any service knowing it exists. The boundary I would
defend is *reservation* and *ordering*: one is about the future and the other about right now.

**"Why is the gateway reactive and nothing else is?"**
The gateway mostly holds open connections. The services depend on where their transactions begin
and end. [ADR-0010](adr/0010-reactive-at-the-edge.md)

**"Why MongoDB as well as PostgreSQL?"**
What four people can book on a given evening takes eight joins from the normalised tables, or one
document. PostgreSQL still decides: an old copy can offer a table that has just gone, and never
book it twice. [ADR-0002](adr/0002-polyglot-persistence.md)

**"What did you get wrong?"**
A guest once could not finish a booking, because accepting a table took a staff permission. A
table could have settled for nothing it had ordered. Both had passed every test of their own
service, and both were found in a minute by using the application. That is why there are browser
tests for whole journeys now.

**"How do you know it works?"**
`make test`: domain rules, services against real databases and Kafka in containers, the web
client, and whole journeys in a browser.
