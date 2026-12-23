# Reservario

A restaurant reservation and table-service platform. Guests book a table, hosts seat them, servers take orders and payment, and managers plan the schedule. Six Kotlin services and a reactive gateway sit behind one React client.

Started as a two-person university assignment; this version was redesigned and built by me.

|  |  |
|---|---|
| ![The floor](docs/images/03-floor.png) | ![A table's order and bill](docs/images/06-till.png) |
| **The floor**, updated live. A booking made anywhere appears here without a refresh. | **The till.** Order, split, discount, take payment, close the table. |
| ![Choosing a time](docs/images/02-booking-times.png) | ![The history](docs/images/05-timeline.png) |
| **Booking a table.** Times come from the restaurant's own schedule. | **The history.** Every action as a sentence, in an append-only table. |

The interface is in Serbian, because the restaurant it was designed for is; every text also has an English translation in [`web/src/i18n`](web/src/i18n).

## Parts worth reading

- **Two people cannot book the same table.** A table's occupancy is a time range, and a PostgreSQL exclusion constraint refuses two that overlap. There is no application lock to forget. [ADR 0001](docs/adr/0001-range-based-occupancy.md)

  ```sql
  EXCLUDE USING gist (table_unit_id WITH =, period WITH &&) WHERE (state = 'ACTIVE')
  ```
- **No event is lost between the database and Kafka.** Each change and its event are written in one transaction, and a separate job publishes the event. [ADR 0008](docs/adr/0008-outbox-and-kafka.md)
- **One schedule mechanism.** Weekly hours, fixed sittings and New Year's Eve are all rules with a priority. Rebuilding the calendar never overwrites a day a person edited.
- **Tables join and divide.** What gets booked is a part of a table, so a party across two tables and two parties at one table work the same way. [ADR 0007](docs/adr/0007-table-unit-atom.md)
- **Every service checks the caller itself.** It verifies the token's signature and the permission at that restaurant, and does not trust the gateway to have done so.

## Architecture

```mermaid
flowchart TB
%% C4 containers: what actually runs, and how the pieces reach each other.
%%
%% The two arrows worth following are the ones that make this system what it is: every write
%% goes to PostgreSQL and to an outbox row in the same transaction, and everything else —
%% the read model, the history, the emails, the live floor — is downstream of Kafka.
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
        notification["notification<br/><i>email</i>"]
    end

    subgraph data["State"]
        pg[("PostgreSQL<br/><i>one database per service<br/>the source of truth</i>")]
        mongo[("MongoDB<br/><i>availability day documents</i>")]
        redis[("Redis<br/><i>cache · seat holds · limits · idempotency</i>")]
        kafka{{"Kafka<br/><i>protobuf event log</i>"}}
    end

    spa -->|"HTTPS · JSON"| gw
    gw -.->|"SSE"| spa
    gw -->|"gRPC"| identity & restaurant & reservation & ordering & timeline & notification

    identity & restaurant & reservation & ordering --> pg
    reservation --> mongo
    reservation --> redis
    gw --> redis

    pg -->|"transactional outbox"| kafka
    kafka --> reservation & timeline & notification & ordering
    kafka -.->|"live floor"| gw
    notification --> mailpit["SMTP / Mailpit"]

    classDef ui fill:#f2ece4,stroke:#8b7b64,color:#241d16
    classDef svc fill:#fbf8f4,stroke:#8b7b64,color:#241d16
    classDef store fill:#e6efe6,stroke:#2f6b3f,color:#24502f
    classDef edgeStyle fill:#7a4522,stroke:#5e3419,color:#fff9f3
    class spa ui
    class identity,restaurant,reservation,ordering,timeline,notification svc
    class pg,mongo,redis,kafka,mailpit store
    class gw edgeStyle
```

PostgreSQL holds the truth, with one database per service. MongoDB holds availability documents that can be rebuilt from events. Redis caches availability, holds a table for 90 seconds while a guest types, and counts rate limits.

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

The first run builds seven images one at a time, so allow it several minutes. It also writes `deploy/.env` with random secrets. The seed creates a restaurant with a menu, staff and bookings for tonight, then prints a sign-in for each role.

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
| `WEB_ORIGINS` | Browser origins the gateway accepts, separated by commas | No | Default: `http://localhost:5173,http://localhost:4173` |

The token-signing key itself is not configured: identity-service generates it on first start and stores it encrypted.

These have defaults that suit a service started outside Docker. Compose sets the ones it needs.

| Variable | What it is for | Default |
|---|---|---|
| `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_APP_USER` | Where Postgres is, and the role's name | `localhost`, `5432`, `reservario_app` |
| `MONGO_URI` | Availability documents | `mongodb://localhost:27017/reservario_read` |
| `REDIS_HOST`, `REDIS_PORT` | Cache, holds and rate limits | `localhost`, `6379` |
| `KAFKA_BOOTSTRAP` | Event log | `localhost:9092` |
| `ACCESS_TOKEN_TTL_SECONDS`, `REFRESH_TOKEN_TTL` | How long a sign-in lasts | `600`, `30d` |
| `IDENTITY_REFRESH_SECONDS` | How often the gateway re-reads keys and permissions | `60` |
| `BILLING_TIMEZONE` | Which year a receipt number belongs to | `Europe/Belgrade` |
| `SMTP_HOST`, `SMTP_PORT`, `MAIL_FROM` | Outgoing mail | `localhost`, `1025`, `rezervacije@reservario.local` |
| `HTTP_PORT`, `GRPC_PORT` | The service's own ports | 8101–8106 and 9101–9106; the gateway uses 8080 |
| `<SERVICE>_GRPC_HOST`, `<SERVICE>_GRPC_PORT` | Where to find another service, for example `IDENTITY_GRPC_HOST` | `localhost` and that service's port |
| `VITE_API_URL` | API address, read when the web client is built | `/api` |

To run one service from Gradle against the containers:

```bash
docker compose -f deploy/docker-compose.yml up -d
set -a; . deploy/.env; set +a
./gradlew :services:identity-service:bootRun
```

## Tests

| Command | Covers | Last run |
|---|---|---|
| `./gradlew test` | Domain rules | 198 passed |
| `./gradlew integrationTest` | Services against real Postgres, Mongo, Redis and Kafka in containers | 258 passed |
| `cd web && npm test` | Components and the API client | 84 passed |
| `cd web && npx playwright test` | Main flows in a browser, against the running stack | 14 passed |

`./gradlew ktlintCheck detekt` and `npm run lint` check style.

## Known limits

- Built to run on one machine. There is no TLS, no production deployment, and Mongo, Redis and Kafka run without passwords, so Compose publishes every port on `127.0.0.1` only.
- Menu items, prices, schedule rules, shifts and roles are edited through the API. The screens cover switching an item off, editing tables, publishing shifts and rebuilding the calendar. There is no password reset.
- A booking code is enough to look up or read a booking, contact details included.
- Seating a guest without a booking opens a bill but does not hold the table for bookings, so it can still be offered online.
- A bill cannot be split again once part of it is paid.
- Reloading a page again before it has finished loading can sign you out. The interrupted request had already used up the refresh token, and a used token counts as stolen.
- The add-staff form does not work: it has no way to say which account the person has.
- The notification bell checks once a minute rather than live. Notifications otherwise go out by email, which the demo catches in Mailpit at `http://localhost:8025`.
- Someone who works at two restaurants gets links to only one of them.

## Documentation

[System design](docs/specs/2026-08-29-reservario-design.md) · [Database](docs/specs/2026-08-29-database-design.md) · [API and events](docs/specs/2026-08-29-api-and-events.md) · [Web client](docs/specs/2026-08-29-web-client.md) · [Operations](docs/OPERATIONS.md)
