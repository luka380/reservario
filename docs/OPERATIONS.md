# Running Reservario

What to do when something needs doing. Every command here has been run against the stack in
`deploy/docker-compose.yml`.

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
HTTP port (8101–8106; the gateway is 8080). The mail server is left out of health: messages
wait for it, so its absence is no reason to restart a service.

Logs are JSON, one object per line, carrying `service` and the request's correlation id:

```bash
$C logs -f reservation-service | jq -r 'select(.level=="ERROR") | .msg'
$C logs --since 10m api-gateway | jq -r 'select(.correlationId=="…")'
```

Every API response carries `X-Correlation-Id`, and an unexpected error shows it on the screen,
so a screenshot from a user is enough to find the request.

---

## A store is away

Only PostgreSQL is needed for a booking or a payment. Nothing waits for the others longer than a
second or two, and a store that has just failed is left alone for five seconds. All of it recovers
by itself.

| Away | What happens |
|---|---|
| Redis | No rate limits, no holds while a guest types, no cache. A signed-out access token is good until it expires, ten minutes at most. |
| MongoDB | Availability and menus are worked out from PostgreSQL. |
| Kafka | Changes wait in the outbox. The floor says *Izmene kasne* instead of *Uživo* and asks every ten seconds. A party that has just sat down has no bill until Kafka is back. |
| One service | What needs it answers 503 within eight seconds, with a sentence that says to try again. |

---

## A projection has drifted

Availability is answered from Redis, then MongoDB, then PostgreSQL, and PostgreSQL is always
right. A day heals by itself within minutes, because old copies are not trusted. To put a
restaurant right at once:

```bash
curl -s -X POST localhost:8103/actuator/availability/<restaurant-id>    # {"days":62}
```

The search response says which store answered (`CACHE`, `PROJECTION` or `DATABASE`):

```bash
curl -s "localhost:8080/api/restaurants/<id>/availability?date=2026-09-12&partySize=2" \
  | jq '.source, (.offers | length)'
```

If the **replica tables** themselves are wrong (`rep_table_unit`, `rep_business_day`, …), let
the consumer read its events again. Kafka keeps them all. The service has to be stopped, and
has to forget that it has already handled them:

```bash
$C stop reservation-service
$C exec postgres psql -U reservario_app -d reservario_reservation -c \
  "DELETE FROM processed_event WHERE topic = 'reservario.restaurant.events.v1'"
$C exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
  --group reservation-service-replica --topic reservario.restaurant.events.v1 \
  --reset-offsets --to-earliest --execute
$C --profile services up -d reservation-service
```

---

## The outbox is not emptying

A backlog is normal for a second or two; the publisher drains every 500 ms. One that grows
means Kafka cannot be reached. Rows then wait, in order, for as long as it takes: nothing needs
to be done to them once Kafka is back.

```sql
SELECT status, count(*), max(attempts), max(last_error) FROM outbox_event GROUP BY status;
```

`FAILED` is for a row that can never be sent, because it is larger than Kafka accepts. It is set
aside so that the rest can go on. `last_error` says why. Published rows are deleted after a week.

---

## Rotating the signing keys

identity-service signs access tokens and publishes the public keys over gRPC. It replaces the
key by itself every 90 days (`SIGNING_KEY_MAX_AGE`), and keeps publishing the old one until the
last token signed with it has expired. The services fetch a key they have not seen when they
first meet it; the gateway asks every minute.

```sql
SELECT kid, active, created_at, retires_at FROM signing_key ORDER BY created_at DESC;
```

**A key that has leaked** has to go at once, with every token signed by it. Refresh cookies are
not affected, so browsers get a new token without anybody signing in again.

```sql
UPDATE signing_key SET active = false, retires_at = now() WHERE active;
```

```bash
$C restart identity-service   # makes a new key; then restart the others, which cache the old one
```

---

## Revoking a session

Refresh tokens rotate on every use and are tracked as a family. Presenting a spent one is
read as theft, and the whole family is revoked automatically.

```sql
-- Everything a person currently holds
SELECT id, family_id, issued_at, used_at, revoked_at
FROM refresh_token WHERE user_id = '<user-id>' ORDER BY issued_at DESC;

-- Sign them out everywhere
UPDATE refresh_token SET revoked_at = now(), revoke_reason = 'admin'
WHERE user_id = '<user-id>' AND revoked_at IS NULL;
```

The access tokens already out are good for up to ten minutes more. To refuse those as well:

```bash
$C exec redis redis-cli SET "ended:person:<user-id>" "$(date +%s)" EX 86400
```

Signing out, and a change of roles or password, does the same by itself.

---

## Changing what a role may do

In a migration of identity-service that changes `role_permission` and raises
`permission_version`, which is in every token and invalidates every cached copy.
`V3__customer_cannot_read_the_book.sql` is an example.

---

## Adding a restaurant

Its owner does it: anybody with a confirmed e-mail address can open one from the web client, and
becomes its owner. It stays hidden from guests until it has tables, opening hours and a menu.

There is also a platform-wide `ADMIN` role, which no API hands out. It is granted in SQL:

```sql
INSERT INTO user_role_assignment (id, user_id, role_id, scope_type, scope_id, granted_at)
SELECT gen_random_uuid(), '<user-id>', r.id, 'GLOBAL', NULL, now()
FROM role r WHERE r.key = 'ADMIN';
```

---

## Backups

Only PostgreSQL has to survive. MongoDB and Redis hold copies.

```bash
$C exec postgres pg_dumpall -U postgres > reservario-$(date +%F).sql
```

Restore into an empty cluster and start the services.
