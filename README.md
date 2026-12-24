# Reservario

A restaurant reservation and table-service platform. Guests book a table, hosts seat them, servers take orders and payment, and managers plan the schedule. Six Kotlin services and a reactive gateway sit behind one React client.

Started as a two-person university assignment; this version was redesigned and built by me.

|  |  |
|---|---|
| ![The floor](docs/images/floor.png) | ![A table's order and bill](docs/images/till.png) |
| **The floor**, updated live. A booking made anywhere appears here without a refresh. | **The till.** Orders, divided bills, discounts, part payments, refunds, receipts. |
| ![Choosing a time](docs/images/booking.png) | ![Opening hours](docs/images/schedule.png) |
| **Booking a table.** Times come from the restaurant's own schedule. | **Opening hours** as rules. The calendar shows which one decides each day. |
| ![The menu editor](docs/images/menu.png) | ![The history](docs/images/history.png) |
| **The menu**, with extras and prices by the hour. | **The history.** Every action as a sentence, in an append-only table. |

<p><img src="docs/images/phone-booking.png" width="240" alt="Booking on a phone"> <img src="docs/images/phone-floor.png" width="240" alt="The floor on a phone"></p>

The interface is in Serbian, because the restaurant it was designed for is, and switches to English at the top of every page.

## What it does

- **Guests** find a restaurant, see its menu, and book with or without an account. They can change or cancel their booking with its code and the phone's last digits or the e-mail, and get e-mails in their language when something changes and before they are due.
- **Hosts** see the room and the evening live, take bookings by telephone, seat people with and without one, move them, join and divide tables, and block a table.
- **Servers and cashiers** take orders by course, with extras and notes, divide a bill evenly or by dish, take cash, card and vouchers, refund, and print receipts.
- **Managers** draw the floor plan, write the menu and price lists, set opening hours, special days and turn times, plan shifts, add and remove staff, and see takings and the history.
- **Owners** open a restaurant from the browser and take it from nothing to its first paid booking without help from a developer. They can also close it for good.
- **Everybody** can change their own name, phone, e-mail and password.

## Parts worth reading

- **Two people cannot book the same table.** A table's occupancy is a time range, and a PostgreSQL exclusion constraint refuses two that overlap. There is no application lock to forget. [ADR 0001](docs/adr/0001-range-based-occupancy.md)

  ```sql
  EXCLUDE USING gist (table_unit_id WITH =, period WITH &&) WHERE (state = 'ACTIVE')
  ```
- **No event is lost between the database and Kafka.** Each change and its event are written in one transaction, and a separate job publishes the event. [ADR 0008](docs/adr/0008-outbox-and-kafka.md)
- **One schedule mechanism.** Weekly hours, fixed sittings and New Year's Eve are all rules with a priority. Rebuilding the calendar never overwrites a day a person edited.
- **What a guest is shown is what they pay,** also when a bill with a discount and a service charge is divided among seven. A test plays random evenings to check it. [ADR 0013](docs/adr/0013-a-bill-is-priced-once.md)
- **It keeps working without its helpers.** Without Redis, MongoDB or Kafka people still book and pay, within seconds, and the floor says that it is not live. [What happens when](docs/OPERATIONS.md#a-store-is-away)
- **Tables join and divide.** What gets booked is a part of a table, so a party across two tables and two parties at one table work the same way. [ADR 0007](docs/adr/0007-table-unit-atom.md)
- **Every service checks the caller itself.** It verifies the token's signature and the permission at that restaurant, and does not trust the gateway to have done so.

## Architecture

```mermaid
flowchart TB
%% What runs, and how the pieces reach each other. Every write goes to PostgreSQL together with
%% its event; the history, the messages and the live floor all come from Kafka.
    subgraph browser["Browser"]
        spa["React SPA<br/><i>guest · floor · POS · management</i>"]
    end

    subgraph edge["Edge"]
        gw["api-gateway<br/><i>WebFlux + coroutines</i><br/>REST, SSE, JWT, rate limits, idempotency"]
    end

    subgraph services["Domain services — Kotlin, Spring Boot, gRPC"]
        identity["identity<br/><i>accounts, roles, JWKS</i>"]
        restaurant["restaurant<br/><i>floor plan, schedules, staff</i>"]
        reservation["reservation<br/><i>availability, bookings</i>"]
        ordering["ordering<br/><i>menu, orders, bills, receipts</i>"]
        timeline["timeline<br/><i>append-only history</i>"]
        notification["notification<br/><i>e-mails, messages to staff</i>"]
    end

    subgraph data["State"]
        pg[("PostgreSQL<br/><i>one database per service<br/>the source of truth</i>")]
        mongo[("MongoDB<br/><i>availability by day<br/>menu</i>")]
        redis[("Redis<br/><i>cache · seat holds · limits · idempotency</i>")]
        kafka{{"Kafka<br/><i>protobuf event log</i>"}}
    end

    spa -->|"HTTPS · JSON"| gw
    gw -.->|"SSE"| spa
    gw -->|"gRPC"| identity & restaurant & reservation & ordering & timeline & notification

    identity & restaurant & reservation & ordering & timeline & notification --> pg
    reservation & ordering --> mongo
    reservation --> redis
    gw --> redis

    pg -->|"transactional outbox"| kafka
    kafka --> identity & reservation & timeline & notification & ordering
    kafka -.->|"live floor"| gw
    identity & notification --> mail["Mail server<br/><i>Mailpit in development</i>"]

    classDef ui fill:#f2ece4,stroke:#8b7b64,color:#241d16
    classDef svc fill:#fbf8f4,stroke:#8b7b64,color:#241d16
    classDef store fill:#e6efe6,stroke:#2f6b3f,color:#24502f
    classDef edgeStyle fill:#7a4522,stroke:#5e3419,color:#fff9f3
    class spa ui
    class identity,restaurant,reservation,ordering,timeline,notification svc
    class pg,mongo,redis,kafka,mail store
    class gw edgeStyle
```

PostgreSQL holds the truth, with one database per service. MongoDB holds availability and menus in the shape they are read, and can be rebuilt. Redis caches availability, holds a table for 90 seconds while a guest types, counts rate limits and remembers which sessions have ended.

More [diagrams](docs/diagrams/) cover the booking sequence, schedule resolution and the data model. The [decision records](docs/adr/) explain the choices.

## Stack

| | |
|---|---|
| Services | Kotlin 2.4, Spring Boot 4.2, JDK 21, gRPC and Protocol Buffers, Spring JDBC, Flyway |
| Gateway | Spring WebFlux with coroutines: REST in, server-sent events out |
| Data | PostgreSQL 17, MongoDB 7.0, Redis 7, Kafka 4.4 |
| Web | React 19, TypeScript, Vite, TanStack Query |
| Tests | JUnit 5, Testcontainers, Vitest, Playwright |

## Running it

You need Docker, Node 24 or newer, and free ports 5173, 8080, 8025, 5432, 27017, 6379, 9092, 1025, 8101–8106 and 9101–9106.

```bash
./scripts/demo.sh                       # builds, starts and seeds everything
cd web && npm run dev                   # http://localhost:5173
```

The first run builds seven images, so allow it several minutes. It also writes `deploy/.env` with random secrets. The seed creates two restaurants with menus, staff, shifts, and bookings for tonight, then prints a sign-in for each role. E-mails go to Mailpit at `http://localhost:8025`, never outside.

**Those sign-ins are for local demos only.** Their passwords are in this repository, so never run the seed against anything other people can reach.

To stop, run `docker compose -f deploy/docker-compose.yml --profile services down`. To delete the demo data and start over, run `./scripts/demo.sh --fresh`. The [demo script](docs/PRESENTATION.md) walks through the main flows.

**Coming from an older checkout:** no database changed its major version, so existing volumes keep working. Kafka did, but it used to keep its log inside the container, so there is nothing to convert.

## Configuration

`./scripts/demo.sh` fills these in for you. To do it by hand, copy [`deploy/.env.example`](deploy/.env.example) to `deploy/.env`. Git ignores that file.

| Variable | What it is for | Required | How to get it |
|---|---|---|---|
| `POSTGRES_PASSWORD` | Superuser of the Postgres container | Yes | `openssl rand -hex 32` |
| `POSTGRES_APP_PASSWORD` | The database role the services connect as. Fixed when the volume is created. | Yes | `openssl rand -hex 32` |
| `KEY_ENCRYPTION_SECRET` | Encrypts the stored key that signs access tokens. identity-service refuses to start if it is missing, shorter than 32 characters or a placeholder. | Yes | `openssl rand -hex 32` |
| `WEB_URL` | Where the web client is opened. Links in e-mails point here. | No | Default: `http://localhost:5173` |
| `WEB_ORIGINS` | Browser origins the gateway accepts, separated by commas | No | Default: `http://localhost:5173,http://localhost:4173` |
| `SMTP_HOST`, `SMTP_PORT`, `SMTP_USER`, `SMTP_PASSWORD`, `SMTP_AUTH`, `SMTP_STARTTLS`, `MAIL_FROM` | A real mail server | No | Your mail provider. Default: the Mailpit container, no password. |
| `TRUSTED_PROXIES` | Proxies in front of the gateway. Without it, everybody behind one shares a rate limit. | No | Your proxy's address or network, for example `10.0.0.0/8` |

The token-signing key itself is not configured: identity-service generates it on first start and stores it encrypted.

These have defaults that suit a service started outside Docker. Compose sets the ones it needs.

| Variable | What it is for | Default |
|---|---|---|
| `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_APP_USER` | Where Postgres is, and the role's name | `localhost`, `5432`, `reservario_app` |
| `MONGO_URI` | Availability and menus | `mongodb://localhost:27017/reservario_read` |
| `REDIS_HOST`, `REDIS_PORT` | Cache, holds and rate limits | `localhost`, `6379` |
| `KAFKA_BOOTSTRAP` | Event log | `localhost:9092` |
| `ACCESS_TOKEN_TTL_SECONDS`, `REFRESH_TOKEN_TTL` | How long a sign-in lasts | `600`, `30d` |
| `RESET_LINK_TTL`, `VERIFICATION_LINK_TTL` | How long links in e-mails work | `30m`, `48h` |
| `SIGNING_KEY_MAX_AGE` | When the key that signs access tokens is replaced | `90d` |
| `IDENTITY_REFRESH_SECONDS` | How often the gateway re-reads keys and permissions | `60` |
| `HTTP_PORT`, `GRPC_PORT` | The service's own ports | 8101–8106 and 9101–9106; the gateway uses 8080 |
| `<SERVICE>_GRPC_HOST`, `<SERVICE>_GRPC_PORT` | Where to find another service, for example `IDENTITY_GRPC_HOST` | `localhost` and that service's port |
| `VITE_API_URL` | API address, read when the web client is built | `/api` |
| `WEB_PORT`, `GATEWAY_URL` | Port of the web client in development, and the gateway it passes `/api` on to. For another port, set `WEB_URL` and `WEB_ORIGINS` in `deploy/.env` as well. | `5173`, `http://localhost:8080` |

To run one service from Gradle against the containers:

```bash
docker compose -f deploy/docker-compose.yml up -d
set -a; . deploy/.env; set +a
./gradlew :services:identity-service:bootRun
```

## Tests

| Command | Covers | Last run |
|---|---|---|
| `./gradlew test` | Domain rules | 247 passed |
| `./gradlew integrationTest` | Services against real Postgres, Mongo, Redis and Kafka in containers | 501 passed |
| `cd web && npm test` | Components, the API client, translations, colour contrast | 189 passed |
| `cd web && npx playwright test` | Whole journeys in a browser, against the running stack. Before the first run: `npx playwright install chromium`. | 25 passed |

The browser tests settle the demo restaurant's open tables first. They include opening a new restaurant and running it up to its first paid booking, and every page at desktop and phone width. They pass at any hour. To see one around midnight without waiting for it, set `DEMO_TIMEZONE` to somewhere it is late, for example `Atlantic/South_Georgia`, for both `demo.sh --fresh` and the tests.
`./gradlew ktlintCheck detekt`, `npm run lint` and `npx buf lint ../contracts` (in `web`) check style. CI runs all of this, and refuses a change to the contracts that would break a client.

## Known limits

- Built to run on one machine. There is no TLS and no production deployment, and Mongo, Redis and Kafka run without passwords, so Compose publishes every port on `127.0.0.1` only.
- **Card payments are recorded, not made.** There is no terminal and no payment provider. Receipts are not reported to the tax authority. Both need contracts and hardware.
- Messages to guests go by e-mail only. Text messages would need a paid provider.
- What a role may do is fixed in the database and changes with a migration. Who has which role is changed in the browser.
- The notification bell checks once a minute; the floor, the till and the lists are live.
- MongoDB stays at 7.0, supported until August 2027, because 8.0 and later do not start on current Docker Desktop kernels ([SERVER-121912](https://jira.mongodb.org/browse/SERVER-121912)).
- Tested in Chromium and WebKit, the engine of Safari. Firefox has not been tried.

## Documentation

[System design](docs/specs/2026-08-29-reservario-design.md) · [Database](docs/specs/2026-08-29-database-design.md) · [API and events](docs/specs/2026-08-29-api-and-events.md) · [Web client](docs/specs/2026-08-29-web-client.md) · [Operations](docs/OPERATIONS.md)
