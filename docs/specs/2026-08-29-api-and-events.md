# Reservario — API and Event Contracts

**Date:** 2026-08-29
**Status:** Approved
**Parent spec:** [system design](2026-08-29-reservario-design.md)

Protobuf in `contracts/` is the single source of truth. Kotlin stubs and TypeScript types are generated from it; nothing is hand-written twice. The previous project's login bug — a backend returning a bare string while the frontend expected an object — is impossible when the contract is compiled.

---

## 1. Layout and versioning

```
contracts/src/main/proto/reservario/
├── common/v1/         ids.proto · money.proto · page.proto · error.proto · time.proto
├── identity/v1/       identity_service.proto · identity_events.proto
├── restaurant/v1/     restaurant_service.proto · schedule_service.proto · staff_service.proto · restaurant_events.proto
├── reservation/v1/    availability_service.proto · reservation_service.proto · reservation_events.proto
├── ordering/v1/       menu_service.proto · order_service.proto · billing_service.proto · ordering_events.proto
├── timeline/v1/       timeline_service.proto
└── notification/v1/   notification_service.proto
```

Package `reservario.<domain>.v1`. Breaking changes create `v2` alongside `v1`; fields are never renumbered or removed, only deprecated. `buf lint` and `buf breaking` run in CI against the previous commit.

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

### identity/v1

```protobuf
service IdentityService {
  rpc RegisterCustomer   (RegisterCustomerRequest)   returns (AuthTokens);
  rpc Authenticate       (AuthenticateRequest)       returns (AuthTokens);
  rpc Refresh            (RefreshRequest)            returns (AuthTokens);
  rpc Revoke             (RevokeRequest)             returns (google.protobuf.Empty);
  rpc GetJwks            (google.protobuf.Empty)     returns (Jwks);
  rpc GetPermissionCatalog (CatalogRequest)          returns (PermissionCatalog);
  rpc GetMe              (google.protobuf.Empty)     returns (UserProfile);
  rpc ListUsers          (ListUsersRequest)          returns (ListUsersResponse);
  rpc AssignRole         (AssignRoleRequest)         returns (google.protobuf.Empty);
  rpc RevokeRole         (RevokeRoleRequest)         returns (google.protobuf.Empty);
  rpc RequestPasswordReset (EmailRequest)            returns (google.protobuf.Empty);
  rpc ResetPassword      (ResetPasswordRequest)      returns (google.protobuf.Empty);
}

message AuthTokens {
  string access_token = 1;          // RS256 JWT, 10 minutes
  string refresh_token = 2;         // opaque; the gateway moves it into an httpOnly cookie
  int32  expires_in_seconds = 3;
  UserProfile profile = 4;
}
message UserProfile {
  Uuid id = 1; string email = 2; string display_name = 3;
  repeated RestaurantScope scopes = 4;      // per-restaurant roles
  int32 perm_version = 5;
}
```

`AuthTokens` carries the profile, so the client never has to decode a JWT to learn who it is.

### restaurant/v1

```protobuf
service RestaurantService {
  rpc GetRestaurant (GetRestaurantRequest) returns (Restaurant);
  rpc ListRestaurants (ListRestaurantsRequest) returns (ListRestaurantsResponse);
  rpc CreateRestaurant (CreateRestaurantRequest) returns (Restaurant);
  rpc UpdateRestaurant (UpdateRestaurantRequest) returns (Restaurant);
  rpc GetFloorPlan (FloorPlanRequest) returns (FloorPlan);          // areas + tables + units + combinations
  rpc UpsertArea (UpsertAreaRequest) returns (Area);
  rpc UpsertTable (UpsertTableRequest) returns (Table);             // also positions it on the floor plan
  rpc RetireTable (RetireTableRequest) returns (google.protobuf.Empty);
  rpc SplitTable (SplitTableRequest) returns (Table);               // define units A/B on a divisible table
  rpc MergeTables (DefineCombinationRequest) returns (Combination); // define a pre-approved combination
  rpc SetTableStatus (SetTableStatusRequest) returns (Table);       // OUT_OF_SERVICE for tonight
}

service ScheduleService {
  rpc ListPlans (ListPlansRequest) returns (ListPlansResponse);
  rpc UpsertPlan (UpsertPlanRequest) returns (SchedulePlan);
  rpc UpsertRule (UpsertRuleRequest) returns (ScheduleRule);        // DAILY | WEEKLY | DATE | DATE_RANGE
  rpc DeleteRule (DeleteRuleRequest) returns (google.protobuf.Empty);
  rpc SetTurnTimes (SetTurnTimesRequest) returns (google.protobuf.Empty);
  rpc PreviewDays (PreviewDaysRequest) returns (PreviewDaysResponse);   // resolve without persisting
  rpc GetBusinessDay (GetBusinessDayRequest) returns (BusinessDay);
  rpc OverrideBusinessDay (OverrideBusinessDayRequest) returns (BusinessDay);  // manager, any future date
  rpc EditToday (EditTodayRequest) returns (BusinessDay);                      // staff, today only
  rpc Materialize (MaterializeRequest) returns (MaterializeResponse);          // admin/manual trigger
}

service StaffService {
  rpc ListStaff (ListStaffRequest) returns (ListStaffResponse);
  rpc UpsertStaff (UpsertStaffRequest) returns (StaffMember);
  rpc UpsertSection (UpsertSectionRequest) returns (ServiceSection);
  rpc PlanShift (PlanShiftRequest) returns (Shift);
  rpc PublishShifts (PublishShiftsRequest) returns (google.protobuf.Empty);
  rpc AssignServer (AssignServerRequest) returns (Assignment);   // scope = TABLE | AREA | SECTION
  rpc GetDayRoster (GetDayRosterRequest) returns (DayRoster);
}
```

`PreviewDays` matters more than it looks: a manager changing the weekly template sees exactly which of the next 60 days change, before committing.

### reservation/v1

```protobuf
service AvailabilityService {
  rpc SearchAvailability (SearchAvailabilityRequest) returns (AvailabilityResponse);
  rpc GetDayGrid (GetDayGridRequest) returns (DayGrid);         // staff view: every unit, every slot
  rpc HoldSlot (HoldSlotRequest) returns (SlotHold);            // 90-second Redis hold
  rpc ReleaseHold (ReleaseHoldRequest) returns (google.protobuf.Empty);
}

message SearchAvailabilityRequest {
  Uuid restaurant_id = 1; BusinessDate date = 2; int32 party_size = 3;
  google.protobuf.Timestamp preferred_at = 4;
  int32 window_minutes = 5;            // "within ±60 minutes of 19:00"
  Uuid area_id = 6;                    // optional preference
}
message AvailabilityOffer {
  repeated Uuid table_unit_ids = 1; string label = 2;   // 'T12' or 'T5+T6'
  int32 seats = 3; string area_name = 4;
  google.protobuf.Timestamp seating_at = 5; int32 turn_minutes = 6;
  bool requires_merge = 7;
}

service ReservationService {
  rpc CreateReservation (CreateReservationRequest) returns (Reservation);
  rpc GetReservation (GetReservationRequest) returns (Reservation);
  rpc ListReservations (ListReservationsRequest) returns (ListReservationsResponse);
  rpc ModifyReservation (ModifyReservationRequest) returns (Reservation);
  rpc CancelReservation (CancelReservationRequest) returns (Reservation);
  rpc SeatReservation (SeatReservationRequest) returns (Reservation);
  rpc CompleteReservation (CompleteReservationRequest) returns (Reservation);
  rpc MarkNoShow (MarkNoShowRequest) returns (Reservation);
  rpc AssignTables (AssignTablesRequest) returns (Reservation);   // merge/divide/move, staff override
  rpc BlockTable (BlockTableRequest) returns (google.protobuf.Empty);   // maintenance
  rpc ListGuests (ListGuestsRequest) returns (ListGuestsResponse);
  rpc UpsertGuest (UpsertGuestRequest) returns (Guest);
}
```

`CreateReservation` fails with `FAILED_PRECONDITION` and a `SlotTaken` detail carrying up to five alternative offers — the exclusion-constraint violation turned into something the UI can act on.

### ordering/v1

```protobuf
service MenuService {
  rpc GetMenu (GetMenuRequest) returns (Menu);                  // resolved prices for a given moment
  rpc UpsertSection / UpsertItem / SetItemAvailability / UpsertPriceList / SetPrice / UpsertModifierGroup …
}
service OrderService {
  rpc OpenSession (OpenSessionRequest) returns (TableSession);  // from a reservation, or a walk-in
  rpc GetSession (GetSessionRequest) returns (TableSession);
  rpc ListOpenSessions (ListOpenSessionsRequest) returns (ListOpenSessionsResponse);
  rpc AddLines (AddLinesRequest) returns (Order);
  rpc UpdateLine (UpdateLineRequest) returns (Order);
  rpc VoidLine (VoidLineRequest) returns (Order);               // requires order:void
  rpc FireCourse (FireCourseRequest) returns (Order);
  rpc MoveSession (MoveSessionRequest) returns (TableSession);  // guests changed table
  rpc CloseSession (CloseSessionRequest) returns (TableSession);
}
service BillingService {
  rpc OpenBill (OpenBillRequest) returns (Bill);
  rpc SplitBill (SplitBillRequest) returns (SplitBillResponse);  // by item, by share, or evenly
  rpc ApplyDiscount (ApplyDiscountRequest) returns (Bill);
  rpc TakePayment (TakePaymentRequest) returns (Payment);
  rpc IssueReceipt (IssueReceiptRequest) returns (Receipt);
  rpc GetReceipt (GetReceiptRequest) returns (Receipt);
  rpc ReprintReceipt (ReprintReceiptRequest) returns (Receipt);  // increments reprint_count, logs to timeline
}
```

### timeline/v1 and notification/v1

```protobuf
service TimelineService {
  rpc GetStream (GetStreamRequest) returns (TimelinePage);              // one reservation, one table, one order
  rpc GetRestaurantTimeline (GetRestaurantTimelineRequest) returns (TimelinePage);
  rpc Search (SearchTimelineRequest) returns (TimelinePage);            // by actor, type, date range, payload match
}
service NotificationService {
  rpc List (ListNotificationsRequest) returns (ListNotificationsResponse);
  rpc MarkRead (MarkReadRequest) returns (google.protobuf.Empty);
  rpc GetUnreadCount (google.protobuf.Empty) returns (UnreadCount);
}
```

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
| `identity.events.v1` | `user.registered` · `role.assigned` · `role.revoked` · `permission.catalog.changed` · `password.changed` |
| `restaurant.events.v1` | `restaurant.created/updated` · `area.upserted/retired` · `table.created/updated/retired` · `table.split` · `combination.defined/retired` · `schedule.plan.changed` · `schedule.rule.changed` · `businessday.materialized` · `businessday.overridden` · `businessday.today.edited` · `staff.upserted` · `shift.published` · `assignment.changed` |
| `reservation.events.v1` | `reservation.requested/confirmed/modified/cancelled/seated/completed/no_show` · `reservation.tables.assigned` · `tables.merged` · `table.divided` · `table.blocked/unblocked` · `guest.upserted` |
| `ordering.events.v1` | `session.opened/moved/closed` · `order.lines.added` · `order.line.voided` · `order.course.fired` · `discount.applied` · `bill.opened/split/settled` · `payment.taken` · `receipt.issued/reprinted` |

| Consumer | Subscribes to | Does |
|---|---|---|
| reservation-service | `restaurant.events.v1` | maintains the `rep_*` replica |
| reservation-service | `reservation.events.v1` | rebuilds `availability_day`, `reservation_view`, `floor_state`; busts Redis |
| ordering-service | `reservation.events.v1`, `restaurant.events.v1` | opens sessions on seating; keeps table labels current |
| timeline-service | **all four topics** | appends immutably, deduped on `event_id` |
| notification-service | `reservation.events.v1`, `ordering.events.v1` | guest emails and in-app notifications |
| api-gateway | `reservation.events.v1`, `ordering.events.v1` | pushes SSE frames to connected staff |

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

| Method | Path | Permission |
|---|---|---|
| `POST` | `/api/auth/register` · `/login` · `/refresh` · `/logout` | public |
| `GET` | `/api/auth/me` | authenticated |
| `GET` | `/api/me/permissions?restaurantId` · `/api/me/reservations` | authenticated |
| `GET` | `/api/restaurants` · `/api/restaurants/{idOrSlug}` | public |
| `POST` | `/api/restaurants` | `restaurant:write` (global) |
| `PUT` | `/api/restaurants/{id}` | `restaurant:write` |
| `GET` | `/api/restaurants/{id}/availability?date&partySize&preferredAt&windowMinutes&areaId` | public |
| `GET` | `/api/restaurants/{id}/day-grid?date` | `reservation:read` |
| `POST`/`DELETE` | `/api/restaurants/{id}/holds` | authenticated |
| `GET` | `/api/restaurants/{id}/floor-plan?includeRetired` | public · `floorplan:manage` for retired |
| `PUT`/`DELETE` | `/api/restaurants/{id}/areas` · `/tables` · `/combinations` | `floorplan:manage` |
| `POST` | `/api/restaurants/{id}/tables/{tableId}/status` · `/split` · `/unsplit` | `table:manage` |
| `POST`/`GET` | `/api/restaurants/{id}/reservations` | `reservation:create` · `reservation:read` |
| `GET`/`PUT` | `/api/reservations/{idOrCode}` | authenticated (the service authorises the row) |
| `POST` | `/api/reservations/{id}/cancel` · `/seat` · `/complete` · `/no-show` · `/tables` | authenticated (as above) |
| `POST`/`DELETE` | `/api/restaurants/{id}/blocks` | `table:manage` |
| `GET`/`PUT` | `/api/restaurants/{id}/guests` | `reservation:read` · `reservation:modify` |
| `GET`/`PUT` | `/api/restaurants/{id}/schedule/plans` · `/plans/{id}/rules` · `/turn-times` | `schedule:read` · `schedule:write:template` |
| `GET` | `/api/restaurants/{id}/schedule/preview?days` | `schedule:read` |
| `POST` | `/api/restaurants/{id}/schedule/materialize?days` | `schedule:write:template` |
| `GET` | `/api/restaurants/{id}/days` · `/days/{date}` | public |
| `POST` | `/api/restaurants/{id}/days/{date}/override` | `schedule:override:future` |
| `POST` | `/api/restaurants/{id}/days/today` | `schedule:write:today` |
| `GET`/`PUT`/`DELETE` | `/api/restaurants/{id}/staff` · `/sections` | `staff:read` · `staff:manage` · `assignment:manage` |
| `POST`/`DELETE` | `/api/restaurants/{id}/shifts` · `/shifts/publish` | `shift:manage` |
| `POST` | `/api/restaurants/{id}/assignments` | `assignment:manage` |
| `GET` | `/api/restaurants/{id}/roster?date` | `staff:read` |
| `GET` | `/api/restaurants/{id}/menu?menuId&at&includeUnavailable` | public · `menu:manage` for unavailable |
| `PUT`/`DELETE` | `/api/restaurants/{id}/menu` · `/items` · `/modifier-groups` | `menu:manage` |
| `PUT`/`POST` | `/api/restaurants/{id}/menu/price-lists` · `/prices` · `/tax-rates` | `price:manage` |
| `GET`/`POST` | `/api/restaurants/{id}/sessions` · `/sessions/{id}/lines` | `order:create` |
| `POST`/`PUT` | `/sessions/{id}/move` · `/close` · `/lines/{id}` · `/courses/{n}/fire` · `/lines/{id}/serve` | `order:modify` |
| `DELETE` | `/api/restaurants/{id}/sessions/{id}/lines/{lineId}` | `order:void` |
| `GET`/`POST` | `/api/restaurants/{id}/sessions/{id}/bills` · `/bills/split` | `order:create` · `bill:split` |
| `POST` | `/api/restaurants/{id}/sessions/{id}/bills/{billId}/discount` | `discount:apply` |
| `POST` | `/api/restaurants/{id}/bills/{billId}/payments` | `payment:take` |
| `GET`/`POST` | `/api/restaurants/{id}/bills/{billId}/receipt` · `/receipt/reprint` | `receipt:issue` · `receipt:reprint` |
| `GET` | `/api/restaurants/{id}/timeline` · `/timeline/{streamType}/{streamId}` · `/timeline/search` | `timeline:read` |
| `GET`/`POST` | `/api/notifications` · `/{id}/read` · `/read-all` · `/unread-count` | authenticated |
| `GET`/`POST`/`DELETE` | `/api/restaurants/{id}/users` · `/users/roles` | `user:manage` |
| `GET` | `/api/restaurants/{id}/events` | SSE, `reservation:read` |

Four routes are marked *authenticated* rather than carrying a permission, and that is
deliberate: whether a guest may cancel a booking depends on whether it is *their* booking,
which needs the row. Those decisions belong to reservation-service, which has it. The gateway
insists only that somebody is signed in.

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

`GET /api/events/stream?restaurant={id}` emits named events the staff UI subscribes to:

```
event: reservation.changed   data: {"reservationId":"…","status":"SEATED","tableLabels":["T12"]}
event: floor.changed         data: {"unitId":"…","state":"OCCUPIED","sessionId":"…"}
event: order.changed         data: {"sessionId":"…","total":{"amountMinor":486000,"currency":"RSD"}}
event: heartbeat             data: {"at":"…"}
```

The gateway subscribes to Kafka once per instance and fans out through Redis pub/sub, so a second gateway instance does not double-deliver. Reconnection uses `Last-Event-ID`; the client refetches the day on reconnect rather than replaying, because the read model is cheap to re-read.
