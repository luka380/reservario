# Running Reservario

What to do when something needs doing. Every command here has been run against the stack in
`deploy/docker-compose.yml`; the production equivalents differ only in how you reach the
services.

```bash
C="docker compose -f deploy/docker-compose.yml"
```

---

## Is it healthy?

```bash
$C ps                                   # every service reports its own health
curl -s localhost:8080/actuator/health  # the gateway, which needs the rest to be up
```

Each service exposes `/actuator/health`, `/actuator/prometheus` and `/actuator/info` on its
HTTP port (8101–8106; the gateway is 8080). Health is not a formality: the gateway's
`depends_on` waits on it, and so does `scripts/demo.sh`.

Logs are JSON, one object per line, carrying `service` and the request's correlation id:

```bash
$C logs -f reservation-service | jq -r 'select(.level=="ERROR") | .msg'
$C logs --since 10m api-gateway | jq -r 'select(.correlationId=="…")'
```

Every API response carries `X-Correlation-Id`, and every error body repeats it as
`Šifra greške`. A screenshot from a user is enough to find the request.

---

## A projection has drifted

Availability is answered from Redis, then MongoDB, then PostgreSQL — and PostgreSQL is
always right. If a day looks wrong, drop the cheap copies and let them rebuild; nothing is
lost, because none of them is a source of truth.

```bash
# One day, one restaurant: delete the cached document. The next search rebuilds it.
$C exec redis redis-cli DEL "availability:<restaurant-id>:2026-09-12"

# The whole cache. Safe: it is a cache.
$C exec redis redis-cli FLUSHDB

# The Mongo projection for a day. The next miss rebuilds it from the replica tables.
$C exec mongo mongosh reservario_read --quiet --eval \
  'db.availability_day.deleteOne({ _id: "<restaurant-id>:2026-09-12" })'
```

The search response says which tier answered — `CACHE`, `PROJECTION` or `DATABASE` — so you
can watch a rebuild happen:

```bash
curl -s "localhost:8080/api/restaurants/<id>/availability?date=2026-09-12&partySize=2" \
  | jq '.source, (.offers | length)'
```

If the **replica tables** themselves are wrong (`rep_table_unit`, `rep_business_day`, …),
that is a consumer problem, not a cache problem: the events that build them are still in
Kafka. Reset that consumer group and let it read them again.

```bash
$C exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
  --group reservation-service --topic reservario.restaurant.events.v1 \
  --reset-offsets --to-earliest --execute
```

Consumers are idempotent — `processed_event` is keyed on the event id — so replaying is
safe. That is the whole reason at-least-once delivery is acceptable here.

---

## An outbox row is stuck

A row that exhausts its retries lands in `FAILED` with the error that stopped it, rather
than being retried forever or quietly dropped.

```sql
-- Which service, and why
SELECT id, event_type, attempts, last_error, created_at
FROM outbox_event WHERE status = 'FAILED' ORDER BY created_at DESC LIMIT 20;

-- Send it back for another attempt, once the cause is fixed
UPDATE outbox_event SET status = 'PENDING', attempts = 0, last_error = NULL
WHERE id = '<id>';
```

```bash
$C exec postgres psql -U reservario_app -d reservario_reservation -c "…"
```

Backlog is normal for a second or two — the publisher drains every 500 ms. A backlog that
grows means Kafka is unreachable or a payload is unserialisable, and `last_error` says
which.

```sql
SELECT status, count(*) FROM outbox_event GROUP BY status;
```

---

## Rotating the signing keys

Access tokens are RS256. identity-service holds the private keys and publishes the public
half over gRPC; every other service fetches and caches them, and verifies for itself.

Rotation is deliberately gradual, because a hard switch invalidates every token in flight:

1. identity-service generates a new key and publishes it alongside the current one. Both are
   in the JWKS, so tokens signed by either still verify.
2. New tokens are signed with the new key. Old ones keep working until they expire — ten
   minutes.
3. The old key is removed from the JWKS once nothing is signed with it.

```sql
SELECT kid, status, created_at, retired_at FROM signing_key ORDER BY created_at DESC;
```

The other services cache the JWKS for an hour and refetch when they meet an unknown `kid`,
so a new key is picked up on its first use rather than an hour later. The gateway refreshes
on a timer instead, because it must never block an event-loop thread on a fetch; the cost is
a window of up to a minute after a rotation, which is why step 1 keeps both keys live.

**A key that has leaked** is a different operation and is not gradual: retire it immediately
and accept that every token signed with it stops working. Users sign in again; refresh
cookies are unaffected, because they are opaque and stored server-side.

---

## Revoking a session

Refresh tokens rotate on every use and are tracked as a family. Presenting a spent one is
read as theft, and the whole family is revoked automatically.

```sql
-- Everything a person currently holds
SELECT id, family_id, issued_at, used_at, revoked_at
FROM refresh_token WHERE user_id = '<user-id>' ORDER BY issued_at DESC;

-- Sign them out everywhere
UPDATE refresh_token SET revoked_at = now(), revoked_reason = 'admin'
WHERE user_id = '<user-id>' AND revoked_at IS NULL;
```

Access tokens are not revocable — that is what a ten-minute lifetime buys. If you need a
person out *now*, revoke the family and rotate the signing key.

---

## Changing what a role may do

The permission catalogue lives in identity-service and is keyed by `perm_ver`, which rides
in every token. Bump it and every cached copy everywhere is invalidated at once.

```sql
DELETE FROM role_permission
WHERE role_id = (SELECT id FROM role WHERE key = 'SERVER')
  AND permission_id = (SELECT id FROM permission WHERE key = 'receipt:issue');

UPDATE permission_version SET version = version + 1, updated_at = now() WHERE id;
```

Services refetch on the next request; the gateway within a minute. Do this in a migration
rather than by hand where you can — `V3__customer_cannot_read_the_book.sql` is the worked
example, and it exists because a global `CUSTOMER` grant of `reservation:read` let any
signed-in person read every restaurant's guest list.

---

## Adding a restaurant

There is no bootstrap endpoint for the first administrator, on purpose: an API that let an
anonymous caller make themselves one would be a hole rather than a convenience. Register
through the API, then grant `ADMIN` once, in SQL:

```sql
INSERT INTO user_role_assignment (id, user_id, role_id, scope_type, scope_id, granted_at)
SELECT gen_random_uuid(), '<user-id>', r.id, 'GLOBAL', NULL, now()
FROM role r WHERE r.key = 'ADMIN';
```

That account can then create restaurants and assign `OWNER` at each. `deploy/seed/seed.mjs`
does exactly this and is worth reading as the reference.

---

## Backups

PostgreSQL is the only thing that must survive. Mongo and Redis are derived and rebuild
themselves; Kafka retains events, but nothing depends on retention beyond a replay window.

```bash
$C exec postgres pg_dumpall -U postgres > reservario-$(date +%F).sql
```

Restore into an empty cluster, start the services, and let the projections rebuild. The
timeline is in PostgreSQL too — append-only, protected by a trigger and by `REVOKE`, so it
restores as it was written.
