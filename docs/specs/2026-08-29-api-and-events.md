# Reservario — API and Event Contracts

**Date:** 2026-08-29
**Status:** Approved
**Parent spec:** [system design](2026-08-29-reservario-design.md)

Protobuf in `contracts/` is the single source of truth. Kotlin stubs and TypeScript types are generated from it; nothing is hand-written twice. The previous project's login bug — a backend returning a bare string while the frontend expected an object — is impossible when the contract is compiled.

---

## 1. Layout and versioning

```
contracts/src/main/proto/reservario/
├── common/v1/         common.proto
├── identity/v1/       identity_service.proto · identity_events.proto
├── restaurant/v1/     restaurant_service.proto · schedule_service.proto · staff_service.proto · restaurant_events.proto
├── reservation/v1/    reservation_service.proto (availability too) · reservation_events.proto
├── ordering/v1/       menu_service.proto · order_service.proto · billing_service.proto · ordering_events.proto
├── timeline/v1/       timeline_service.proto
└── notification/v1/   notification_service.proto
```

Package `reservario.<domain>.v1`. Breaking changes create `v2` alongside `v1`; fields are never renumbered or removed, only deprecated. `buf lint` and `buf breaking` run in CI, the second against the branch the change is headed for.

## 2. Common types

```protobuf
message Uuid   { string value = 1; }                       // canonical UUID text
message Money  { int64 amount_minor = 1; string currency = 2; }   // 1250 RSD = 125000
message TimeRange { google.protobuf.Timestamp from = 1; google.protobuf.Timestamp to = 2; }
message BusinessDate { int32 year = 1; int32 month = 2; int32 day = 3; }
message PageRequest  { int32 size = 1; string cursor = 2; }
message PageInfo     { string next_cursor = 1; bool has_more = 2; int32 total = 3; }
message ActorRef     { Uuid user_id = 1; string display_name = 2; string role = 3; }
```

Money crosses the wire as minor units in an integer — never a float, never a string that has to be parsed.

## 3. Service contracts

The `.proto` files are the list of calls, with a comment on each that needs one. This is what they are for.

| Service | For |
|---|---|
| `IdentityService` | accounts, sign-in, refresh, e-mail confirmation, password reset, roles at a restaurant, public keys, the permission catalogue |
| `RestaurantService` | restaurants, photos, areas, tables, dividing a table, approved combinations |
| `ScheduleService` | plans and rules, turn times, single days, preview of what a change of rules would do |
| `StaffService` | staff, sections, shifts, who serves which tables, the day's roster |
| `AvailabilityService` | offers for a party, the grid of a day, holds |
| `ReservationService` | bookings and their whole life, guests who walk in, blocked tables, the guest book |
| `MenuService` | menus, dishes, extras, price lists, tax rates |
| `OrderService` | sessions at tables, order lines, courses, moving and closing |
| `BillingService` | splitting, discounts, payments, refunds, receipts, takings |
| `TimelineService` | the history of a restaurant or of one thing in it |
| `NotificationService` | messages for people signed in |

Three answers matter more than they look:

- `AuthTokens` carries the profile, so the client never has to decode a token to learn who it is.
- `PreviewDays` says which of the next days a change of rules would change, before it is saved.
- `CreateReservation` fails with `SLOT_TAKEN` and up to five other offers: a violated constraint turned into something the person can act on.

## 4. gRPC metadata

Every internal call carries:

| Key | Meaning |
|---|---|
| `authorization` | `Bearer <access token>` — forwarded verbatim; **each service verifies it independently** |
| `x-correlation-id` | One id per user action, from browser to logs |
| `x-idempotency-key` | Present on every mutating call originating from a `POST` |
| `x-actor-display-bin` | Actor name as UTF-8 bytes, for timeline snapshots without an extra lookup. Binary, not ASCII: gRPC's ASCII marshaller replaces anything outside 0x20–0x7E with `?`, which would render "Marko Petrović" as "Marko Petrovi?" |

The gateway does not mint identity headers. It forwards the token. A service that trusts a header instead of the token is a service that can be bypassed — the exact hole in the previous project.

## 5. Event catalog

Protobuf on Kafka. Topic `reservario.<domain>.events.v1`, **key = restaurant id**, so all events for one restaurant are strictly ordered. Every event carries a common envelope:

```protobuf
message EventEnvelope {
  Uuid event_id = 1;                          // dedupe key
  string event_type = 2;                      // 'reservation.confirmed'
  Uuid restaurant_id = 3;
  Uuid stream_id = 4; int32 stream_seq = 5;
  google.protobuf.Timestamp occurred_at = 6;
  ActorRef actor = 7;
  Uuid correlation_id = 8; Uuid causation_id = 9;
  google.protobuf.Any payload = 10;
}
```

| Topic | Events |
|---|---|
| `identity.events.v1` | `user.registered` · `role.assigned/revoked` · `email.verified/changed` · `profile.changed` · `password.changed` |
| `restaurant.events.v1` | `restaurant.created/changed` · `area.upserted/retired` · `table.changed/divided/retired` · `combination.defined/retired` · `businessday.materialized/overridden/today.edited` · `staff.deactivated` · `shift.published/cancelled` · `assignment.changed` |
| `reservation.events.v1` | `reservation.confirmed/modified/cancelled/seated/completed/no_show/reinstated/table_ready` · `reservation.tables.assigned` · `tables.merged` · `table.divided/blocked/unblocked` · `guest.upserted` |
| `ordering.events.v1` | `session.opened/moved/closed/bill_requested/bill_request_withdrawn` · `order.lines.added` · `order.line.changed/voided` · `order.course.fired` · `discount.applied/removed` · `bill.opened/split/settled` · `payment.taken/refunded` · `receipt.issued/reprinted` |

| Consumer | Subscribes to | Does |
|---|---|---|
| reservation-service | restaurant, ordering | maintains the `rep_*` replica; ends a booking when its table has paid; cancels what is left when a restaurant closes for good |
| restaurant-service | identity | gives staff lists the new name of whoever changed theirs |
| ordering-service | reservation, restaurant | opens, moves and closes sessions; keeps the letterhead of receipts and the hours of each day |
| identity-service | restaurant | makes whoever opened a restaurant its owner; takes the roles of staff who have left |
| timeline-service | all four | appends, deduped on `event_id` |
| notification-service | all four | e-mails to guests, messages to staff |
| api-gateway | reservation, restaurant, ordering | passes events on to open screens |

Consumers are idempotent on `event_id`; a redelivery is a no-op, not a duplicate.

## 6. REST surface at the gateway

JSON, `camelCase`, RFC 9457 problem details on error. Request and response bodies are the
protobuf JSON mapping of the contract messages, so the browser's generated types and the
services' messages cannot drift apart.

**Everything scoped to a restaurant lives under `/api/restaurants/{id}/`.** A session id or a
reservation id would identify the row perfectly well, but roles are held *at a restaurant* —
the gateway cannot pre-check a permission until it knows which one, and looking it up would
mean a round trip before the check that exists to avoid one. The path carries it, and the path
wins over anything in the body: a request cannot switch restaurants by saying so.

Every endpoint is listed with the permission it takes in
[`EndpointPermissionsIT`](../../services/api-gateway/src/test/kotlin/com/reservario/gateway/EndpointPermissionsIT.kt),
which fails when one is added without a line there, and asks each of them as nobody and as somebody without the permission. In outline:

| Under | What | Who |
|---|---|---|
| `/api/auth` | register, sign in, refresh, sign out, forgotten password, confirming an e-mail, one's own details | anyone, with limits; one's own details signed in |
| `/api/me`, `/api/notifications` | one's own permissions, bookings and messages | signed in |
| `/api/restaurants`, `/{id}`, `/floor-plan`, `/menu`, `/days`, `/availability`, `/photos` | reading what a guest needs in order to book | anyone |
| `/api/restaurants/{id}/holds`, `POST …/reservations` | booking | anyone |
| `/api/reservations/lookup`, `PUT /{id}`, `POST /{id}/cancel` | a booking with its code and the phone's last digits or the e-mail | anyone who has both, its owner, or staff |
| `/api/reservations/{id}/seat`, `/complete`, `/no-show`, … | running the evening | the service decides, from the booking's own restaurant |
| `…/walk-ins`, `/blocks`, `/guests`, `/events` | the floor | `reservation:*`, `table:manage` |
| `…/sessions`, `/bills`, `/payments`, `/receipts` | the till | `order:*`, `bill:split`, `discount:apply`, `payment:*`, `receipt:*` |
| `…/areas`, `/tables`, `/combinations`, `/schedule`, `/menu/*`, `/staff`, `/shifts`, `/users` | management | `floorplan:manage`, `schedule:*`, `menu:manage`, `price:manage`, `staff:manage`, `shift:manage`, `user:manage` |
| `…/takings`, `/timeline` | looking back | `report:view`, `timeline:read` |

Where the table says that the service decides, the answer depends on the booking, which only
reservation-service has.

`Idempotency-Key` is honoured on any `POST` and required on none. A required header turns a
client that forgets it into a failure, and the operations where a duplicate would actually
cost something are already guarded underneath — a second booking for the same table and time
hits the exclusion constraint, and a receipt is idempotent per bill. The key exists so a retry
gets the *same answer* rather than a second attempt at one.

## 7. Errors

One model, three representations.

| Domain error | gRPC status | HTTP | `type` |
|---|---|---|---|
| `SLOT_TAKEN` | `FAILED_PRECONDITION` | 409 | `/errors/slot-taken` (carries alternatives) |
| `OUTSIDE_SERVICE_HOURS` | `FAILED_PRECONDITION` | 409 | `/errors/outside-service-hours` |
| `PARTY_TOO_LARGE` | `INVALID_ARGUMENT` | 422 | `/errors/party-too-large` |
| `BEYOND_BOOKING_HORIZON` | `OUT_OF_RANGE` | 422 | `/errors/beyond-horizon` |
| `UNAUTHENTICATED` | `UNAUTHENTICATED` | 401 | `/errors/unauthenticated` (sign in again) |
| `PERMISSION_DENIED` | `PERMISSION_DENIED` | 403 | `/errors/permission-denied` |
| `NOT_TODAY` | `PERMISSION_DENIED` | 403 | `/errors/not-today` (staff editing another day) |
| `IDEMPOTENCY_KEY_REUSE` | `ABORTED` | 422 | `/errors/idempotency-key-reuse` |
| `STALE_VERSION` | `ABORTED` | 409 | `/errors/stale-version` |
| `NOT_FOUND` | `NOT_FOUND` | 404 | `/errors/not-found` |
| `CONFLICT` | `FAILED_PRECONDITION` | 409 | `/errors/conflict` (the message says what is in the way) |
| `INVALID` | `INVALID_ARGUMENT` | 400 | `/errors/invalid` (carries the field) |
| `RATE_LIMITED` | `RESOURCE_EXHAUSTED` | 429 | `/errors/rate-limited` |

`UNAUTHENTICATED` and `PERMISSION_DENIED` are kept apart deliberately: the first means the
token is missing, expired or no longer believed, and the client's next move is to refresh and
retry; the second means the caller is known and still not allowed, and retrying achieves
nothing. Collapsing them would make the web client either refresh in a loop or give up on a
token it could have renewed.

Error metadata travels in gRPC trailers, which are ASCII. It therefore carries only machine
values — a permission key, a count, a date — never prose. Explanations belong in the message,
which is UTF-8 the whole way.

Every response carries the `correlationId`, so a screenshot of an error is enough to find the request in the logs.

## 8. Server-sent events

`GET /api/restaurants/{id}/events` sends an event for everything that happens at the restaurant, named as in section 5:

```
id: 0199…            event: reservation.seated
data: {"eventId":"0199…","eventType":"reservation.seated","restaurantId":"…","streamId":"…","occurredAt":"…"}
```

It says that something changed and not what to. The client fetches the affected queries again, so there are no rules to repeat in the browser. A comment every twenty seconds keeps proxies from closing the connection, and it ends when the token it was opened with expires.

Each gateway instance reads Kafka itself, in a consumer group of its own, so every instance sees every event and nothing has to pass them on. There is no `Last-Event-ID`: after a gap the client refetches what it shows.
