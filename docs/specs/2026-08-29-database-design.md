# Reservario — Database Design

**Date:** 2026-08-29
**Status:** Approved
**Parent spec:** [system design](2026-08-29-reservario-design.md)

PostgreSQL 17. One database per service, no cross-database queries, no shared tables. Every statement below is the intended Flyway `V1__*.sql` content, trimmed of comments.

---

## 0. Conventions

| Convention | Rule |
|---|---|
| Primary keys | `uuid`, generated as **UUIDv7** in `platform/core` so keys are time-ordered and index locality is good. `DEFAULT gen_random_uuid()` is a safety net for manual inserts. |
| Enumerations | `text` + `CHECK (col IN (…))`, never PostgreSQL `ENUM`. Adding a value is a one-line migration instead of a type alteration, and Spring Data JDBC maps it without a custom converter. |
| Money | `numeric(12,2)` plus a `char(3)` ISO-4217 code. Never `float`. |
| Time | `timestamptz` for instants, `date` for restaurant-local business dates, `time` for wall-clock schedule boundaries. |
| Deletion | Soft. `status = 'RETIRED'` plus `retired_at`. Rows referenced by history are never removed. |
| Auditing columns | `created_at`, `updated_at`, and `version int` for optimistic locking where concurrent edits are plausible. |
| Naming | `snake_case`, singular table names, `ux_` unique indexes, `ix_` plain indexes, `fk_`, `ck_`. |

Extensions used: `citext` (case-insensitive email and slug), `btree_gist` (equality columns inside GiST exclusion constraints).

---

## 1. `reservario_identity`

```sql
CREATE EXTENSION IF NOT EXISTS citext;

CREATE TABLE user_account (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    email           citext      NOT NULL UNIQUE,
    phone           text,
    display_name    text        NOT NULL,
    status          text        NOT NULL DEFAULT 'ACTIVE'
                    CHECK (status IN ('ACTIVE','LOCKED','DISABLED')),
    email_verified  boolean     NOT NULL DEFAULT false,
    failed_attempts int         NOT NULL DEFAULT 0,
    locked_until    timestamptz,
    last_login_at   timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    version         int         NOT NULL DEFAULT 0
);

CREATE TABLE credential (
    user_id       uuid PRIMARY KEY REFERENCES user_account(id) ON DELETE CASCADE,
    algorithm     text        NOT NULL DEFAULT 'argon2id',
    password_hash text        NOT NULL,
    must_change   boolean     NOT NULL DEFAULT false,
    updated_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE permission (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    key         text NOT NULL UNIQUE,        -- 'reservation:cancel'
    resource    text NOT NULL,               -- 'reservation'
    action      text NOT NULL,               -- 'cancel'
    description text NOT NULL
);

CREATE TABLE role (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    key              text    NOT NULL UNIQUE,   -- 'MANAGER'
    name             text    NOT NULL,
    description      text    NOT NULL,
    is_system        boolean NOT NULL DEFAULT true,
    assignable_scope text    NOT NULL CHECK (assignable_scope IN ('GLOBAL','RESTAURANT','BOTH'))
);

CREATE TABLE role_permission (
    role_id       uuid NOT NULL REFERENCES role(id) ON DELETE CASCADE,
    permission_id uuid NOT NULL REFERENCES permission(id) ON DELETE CASCADE,
    PRIMARY KEY (role_id, permission_id)
);

CREATE TABLE user_role_assignment (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    uuid NOT NULL REFERENCES user_account(id) ON DELETE CASCADE,
    role_id    uuid NOT NULL REFERENCES role(id),
    scope_type text NOT NULL CHECK (scope_type IN ('GLOBAL','RESTAURANT')),
    scope_id   uuid,                                  -- restaurant id, null when GLOBAL
    granted_by uuid REFERENCES user_account(id),
    granted_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz,
    CONSTRAINT ck_scope CHECK ((scope_type = 'GLOBAL') = (scope_id IS NULL))
);
CREATE UNIQUE INDEX ux_assignment
    ON user_role_assignment (user_id, role_id, scope_type, scope_id) NULLS NOT DISTINCT;
CREATE INDEX ix_assignment_scope ON user_role_assignment (scope_id, role_id);

CREATE TABLE refresh_token (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     uuid NOT NULL REFERENCES user_account(id) ON DELETE CASCADE,
    family_id   uuid NOT NULL,
    token_hash  bytea NOT NULL UNIQUE,        -- sha256 of the opaque value
    issued_at   timestamptz NOT NULL DEFAULT now(),
    expires_at  timestamptz NOT NULL,
    used_at     timestamptz,
    revoked_at  timestamptz,
    revoke_reason text,
    replaced_by uuid REFERENCES refresh_token(id),
    user_agent  text,
    ip          inet
);
CREATE INDEX ix_refresh_family ON refresh_token (family_id) WHERE revoked_at IS NULL;
CREATE INDEX ix_refresh_expiry ON refresh_token (expires_at);

CREATE TABLE signing_key (
    kid            text PRIMARY KEY,
    algorithm      text NOT NULL DEFAULT 'RS256',
    public_key_pem text NOT NULL,
    private_key_enc bytea NOT NULL,           -- sealed with KEY_ENCRYPTION_SECRET from the environment
    active         boolean NOT NULL DEFAULT true,
    created_at     timestamptz NOT NULL DEFAULT now(),
    retires_at     timestamptz
);

CREATE TABLE password_reset_token (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES user_account(id) ON DELETE CASCADE,
    token_hash bytea NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    used_at timestamptz
);

CREATE TABLE permission_version (
    id boolean PRIMARY KEY DEFAULT true CHECK (id),   -- single row
    version int NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE login_attempt (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    email citext NOT NULL,
    succeeded boolean NOT NULL,
    ip inet,
    user_agent text,
    attempted_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_login_attempt ON login_attempt (email, attempted_at DESC);
```

**Refresh-token rotation.** Every refresh sets `used_at` on the presented row, inserts a successor, and links them via `replaced_by`. If a token that already has `used_at` is presented again, the entire `family_id` is revoked — the standard stolen-token defence.

**`perm_ver`.** A single-row `permission_version` table holds an integer bumped whenever `role_permission` changes. It rides in the access token and keys the Redis catalogue, so a permission change invalidates every cached copy at once.

### 1.1 Seeded permission catalogue

```
restaurant:read  restaurant:write  floorplan:manage  table:manage
schedule:read  schedule:write:template  schedule:write:today  schedule:override:future
reservation:read  reservation:create  reservation:modify  reservation:cancel
reservation:seat  reservation:assign  reservation:override
staff:read  staff:manage  shift:manage  assignment:manage
menu:read  menu:manage  price:manage
order:create  order:modify  order:void  discount:apply
bill:split  payment:take  receipt:issue  receipt:reprint
report:view  timeline:read  user:manage
```

| Role | Permissions |
|---|---|
| `CUSTOMER` | `restaurant:read`, `schedule:read`, `menu:read`, `reservation:create`, and read/cancel of **own** reservations (ownership is checked in the service, not encoded in the key) |
| `SERVER` | customer set + `reservation:read`, `reservation:seat`, `order:*` except `void`, `payment:take`, `receipt:issue`, `schedule:read` |
| `HOST` | `reservation:read/create/modify/cancel/seat/assign`, `table:manage` (status only), `schedule:write:today` |
| `BARTENDER` | `order:create`, `order:modify`, `payment:take`, `menu:read` |
| `MANAGER` | all of the above + `order:void`, `discount:apply`, `bill:split`, `receipt:reprint`, `schedule:write:template`, `schedule:override:future`, `staff:manage`, `shift:manage`, `assignment:manage`, `menu:manage`, `price:manage`, `reservation:override`, `timeline:read` |
| `OWNER` | manager set + `restaurant:write`, `floorplan:manage`, `report:view`, `user:manage` |
| `ADMIN` | everything, `GLOBAL` scope only |

---

## 2. `reservario_restaurant`

```sql
CREATE EXTENSION IF NOT EXISTS citext;
CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE restaurant (
    id        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    slug      citext NOT NULL UNIQUE,
    name      text   NOT NULL,
    description text,
    timezone  text   NOT NULL DEFAULT 'Europe/Belgrade',   -- IANA
    currency  char(3) NOT NULL DEFAULT 'RSD',
    locale    text   NOT NULL DEFAULT 'sr-RS',
    phone text, email citext, website text,
    address_line text, city text, country char(2), latitude numeric(9,6), longitude numeric(9,6),
    booking_horizon_days int NOT NULL DEFAULT 60 CHECK (booking_horizon_days BETWEEN 1 AND 365),
    min_party_size int NOT NULL DEFAULT 1,
    max_party_size int NOT NULL DEFAULT 20,
    owner_user_id uuid NOT NULL,
    status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','ACTIVE','SUSPENDED','RETIRED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version int NOT NULL DEFAULT 0,
    CHECK (min_party_size >= 1 AND max_party_size >= min_party_size)
);

CREATE TABLE dining_area (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    name text NOT NULL,
    display_order int NOT NULL DEFAULT 0,
    indoor boolean NOT NULL DEFAULT true,
    smoking boolean NOT NULL DEFAULT false,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','RETIRED')),
    retired_at timestamptz,
    UNIQUE (restaurant_id, name)
);

CREATE TABLE dining_table (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    area_id uuid REFERENCES dining_area(id),
    label text NOT NULL,                        -- 'T12'
    seats_min int NOT NULL DEFAULT 1,
    seats_max int NOT NULL,
    shape text NOT NULL DEFAULT 'RECTANGLE' CHECK (shape IN ('RECTANGLE','ROUND','SQUARE','BOOTH','BAR')),
    pos_x numeric(8,2), pos_y numeric(8,2),
    width numeric(8,2), height numeric(8,2), rotation numeric(5,2) DEFAULT 0,
    combinable boolean NOT NULL DEFAULT true,
    divisible  boolean NOT NULL DEFAULT false,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','OUT_OF_SERVICE','RETIRED')),
    retired_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version int NOT NULL DEFAULT 0,
    UNIQUE (restaurant_id, label),
    CHECK (seats_max >= seats_min AND seats_min >= 1)
);

-- The atomic bookable piece. Every table has at least one.
CREATE TABLE table_unit (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    table_id uuid NOT NULL REFERENCES dining_table(id),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),   -- denormalised for partition-free filtering
    label text NOT NULL,                        -- 'whole' | 'A' | 'B'
    seats int NOT NULL CHECK (seats >= 1),
    display_order int NOT NULL DEFAULT 0,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','RETIRED')),
    UNIQUE (table_id, label)
);

CREATE TABLE table_combination (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    label text NOT NULL,                        -- 'T5+T6'
    seats_min int NOT NULL,
    seats_max int NOT NULL,                     -- two 4-tops joined seat 8–10, not 8
    auto_assignable boolean NOT NULL DEFAULT true,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','RETIRED')),
    UNIQUE (restaurant_id, label),
    CHECK (seats_max >= seats_min)
);

CREATE TABLE table_combination_member (
    combination_id uuid NOT NULL REFERENCES table_combination(id) ON DELETE CASCADE,
    table_unit_id  uuid NOT NULL REFERENCES table_unit(id),
    PRIMARY KEY (combination_id, table_unit_id)
);
```

### 2.1 Staff, shifts, assignments

```sql
CREATE TABLE staff_member (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    user_id uuid NOT NULL,                       -- identity-service user
    display_name text NOT NULL,                  -- snapshot, so history survives
    position text NOT NULL CHECK (position IN ('SERVER','HOST','BARTENDER','MANAGER','CHEF')),
    hired_at date, ended_at date,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE')),
    UNIQUE (restaurant_id, user_id)
);

-- A named group of tables one server covers. Restaurant jargon: "section".
CREATE TABLE service_section (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    name text NOT NULL,
    color text,
    UNIQUE (restaurant_id, name)
);
CREATE TABLE service_section_table (
    section_id uuid NOT NULL REFERENCES service_section(id) ON DELETE CASCADE,
    table_id   uuid NOT NULL REFERENCES dining_table(id),
    PRIMARY KEY (section_id, table_id)
);

CREATE TABLE shift (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    staff_id uuid NOT NULL REFERENCES staff_member(id),
    business_date date NOT NULL,
    period tstzrange NOT NULL,
    position text NOT NULL,
    status text NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('PLANNED','PUBLISHED','CANCELLED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    EXCLUDE USING gist (staff_id WITH =, period WITH &&) WHERE (status <> 'CANCELLED')
);
CREATE INDEX ix_shift_day ON shift (restaurant_id, business_date);

-- "Servers can be assigned tables or areas" — one table, three scopes.
CREATE TABLE staff_assignment (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    shift_id uuid NOT NULL REFERENCES shift(id) ON DELETE CASCADE,
    scope_type text NOT NULL CHECK (scope_type IN ('TABLE','AREA','SECTION')),
    scope_id uuid NOT NULL,
    period tstzrange NOT NULL,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    -- one scope cannot be covered by two people at the same moment
    EXCLUDE USING gist (scope_type WITH =, scope_id WITH =, period WITH &&)
);
```

Two exclusion constraints doing real work: nobody is rostered twice at once, and no table is covered by two servers at once. Both are database guarantees, not application conventions.

### 2.2 Schedules

```sql
CREATE TABLE schedule_plan (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    name text NOT NULL,                      -- 'Redovni raspored', 'Leto 2026', 'Nova godina'
    priority int NOT NULL DEFAULT 0,         -- higher wins
    active_from date, active_to date,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('DRAFT','ACTIVE','ARCHIVED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    version int NOT NULL DEFAULT 0
);

CREATE TABLE schedule_rule (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    plan_id uuid NOT NULL REFERENCES schedule_plan(id) ON DELETE CASCADE,
    recurrence text NOT NULL CHECK (recurrence IN ('DAILY','WEEKLY','DATE','DATE_RANGE')),
    weekday_mask smallint,        -- bit 0 = Monday … bit 6 = Sunday, for WEEKLY
    specific_date date,           -- for DATE
    range_from date, range_to date,
    priority int NOT NULL DEFAULT 0,
    is_closed boolean NOT NULL DEFAULT false,
    note text,
    CONSTRAINT ck_recurrence_shape CHECK (
        (recurrence = 'DAILY'      AND weekday_mask IS NULL AND specific_date IS NULL AND range_from IS NULL)
     OR (recurrence = 'WEEKLY'     AND weekday_mask IS NOT NULL AND specific_date IS NULL)
     OR (recurrence = 'DATE'       AND specific_date IS NOT NULL AND weekday_mask IS NULL)
     OR (recurrence = 'DATE_RANGE' AND range_from IS NOT NULL AND range_to IS NOT NULL AND range_to >= range_from)
    )
);

CREATE TABLE service_window (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    rule_id uuid NOT NULL REFERENCES schedule_rule(id) ON DELETE CASCADE,
    name text NOT NULL,                                  -- 'Ručak', 'Večera'
    opens_at time NOT NULL,
    closes_at time NOT NULL,
    crosses_midnight boolean NOT NULL DEFAULT false,     -- closes_at 02:00 belongs to the same business day
    slot_mode text NOT NULL DEFAULT 'FIXED' CHECK (slot_mode IN ('FIXED','FLEXIBLE')),
    slot_interval_minutes int NOT NULL DEFAULT 30 CHECK (slot_interval_minutes BETWEEN 5 AND 240),
    last_seating_minutes_before_close int NOT NULL DEFAULT 60,
    max_covers_per_interval int,                          -- kitchen pacing; null = unlimited
    display_order int NOT NULL DEFAULT 0
);
CREATE TABLE service_window_area (
    window_id uuid NOT NULL REFERENCES service_window(id) ON DELETE CASCADE,
    area_id   uuid NOT NULL REFERENCES dining_area(id),
    PRIMARY KEY (window_id, area_id)
);

CREATE TABLE turn_time_rule (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    party_range int4range NOT NULL,          -- [1,3) = parties of 1–2
    minutes int NOT NULL CHECK (minutes BETWEEN 15 AND 480),
    EXCLUDE USING gist (restaurant_id WITH =, party_range WITH &&)
);
```

`turn_time_rule` uses an `int4range` with an exclusion constraint so a restaurant can never define two overlapping party-size bands — a class of configuration bug removed at the schema level.

### 2.3 Materialised days

```sql
CREATE TABLE business_day (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL REFERENCES restaurant(id),
    business_date date NOT NULL,
    source text NOT NULL CHECK (source IN ('MATERIALIZED','OVERRIDE','TODAY_EDIT')),
    status text NOT NULL CHECK (status IN ('OPEN','CLOSED')),
    resolved_rule_id uuid REFERENCES schedule_rule(id),
    note text,
    generated_at timestamptz NOT NULL DEFAULT now(),
    updated_by uuid,
    version int NOT NULL DEFAULT 0,
    UNIQUE (restaurant_id, business_date)
);

CREATE TABLE business_day_window (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    business_day_id uuid NOT NULL REFERENCES business_day(id) ON DELETE CASCADE,
    name text NOT NULL,
    opens_at timestamptz NOT NULL,          -- resolved to absolute instants in the restaurant's timezone
    closes_at timestamptz NOT NULL,
    last_seating_at timestamptz NOT NULL,
    slot_mode text NOT NULL,
    slot_interval_minutes int NOT NULL,
    max_covers_per_interval int,
    display_order int NOT NULL DEFAULT 0,
    CHECK (closes_at > opens_at AND last_seating_at <= closes_at)
);
CREATE TABLE business_day_window_area (
    window_id uuid NOT NULL REFERENCES business_day_window(id) ON DELETE CASCADE,
    area_id uuid NOT NULL REFERENCES dining_area(id),
    PRIMARY KEY (window_id, area_id)
);

-- Staff closing a broken table for today, or opening one that is normally off-plan.
CREATE TABLE business_day_table_exception (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    business_day_id uuid NOT NULL REFERENCES business_day(id) ON DELETE CASCADE,
    table_id uuid NOT NULL REFERENCES dining_table(id),
    kind text NOT NULL CHECK (kind IN ('CLOSED','ADDED')),
    effective_from timestamptz,
    reason text,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (business_day_id, table_id)
);
```

**Resolution order for a date D:** all rules whose recurrence matches D, from every active plan, ordered by `plan.priority DESC, rule.priority DESC, specificity DESC` (`DATE` > `DATE_RANGE` > `WEEKLY` > `DAILY`). The winner's windows are resolved into absolute instants using the restaurant's timezone and written as `business_day` + `business_day_window`.

**Materialisation** runs nightly and on demand, `booking_horizon_days` ahead. It is idempotent and **never overwrites a row whose `source` is `OVERRIDE` or `TODAY_EDIT`** — a human decision about a specific date always beats the template.

---

## 3. `reservario_reservation`

### 3.1 The replica

Maintained solely by the Kafka consumer, never written by request handlers. Prefixed `rep_` so nobody mistakes it for owned data.

```sql
CREATE TABLE processed_event (           -- idempotent consumption
    event_id uuid PRIMARY KEY,
    topic text NOT NULL,
    consumed_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE rep_restaurant (
    id uuid PRIMARY KEY, name text NOT NULL, timezone text NOT NULL,
    currency char(3) NOT NULL, booking_horizon_days int NOT NULL,
    min_party_size int NOT NULL, max_party_size int NOT NULL,
    status text NOT NULL, updated_at timestamptz NOT NULL
);
CREATE TABLE rep_dining_area  (id uuid PRIMARY KEY, restaurant_id uuid NOT NULL, name text NOT NULL, status text NOT NULL);
CREATE TABLE rep_dining_table (id uuid PRIMARY KEY, restaurant_id uuid NOT NULL, area_id uuid,
                               label text NOT NULL, seats_min int NOT NULL, seats_max int NOT NULL,
                               combinable boolean NOT NULL, divisible boolean NOT NULL, status text NOT NULL);
CREATE TABLE rep_table_unit   (id uuid PRIMARY KEY, table_id uuid NOT NULL, restaurant_id uuid NOT NULL,
                               label text NOT NULL, seats int NOT NULL, status text NOT NULL);
CREATE TABLE rep_table_combination (id uuid PRIMARY KEY, restaurant_id uuid NOT NULL, label text NOT NULL,
                               seats_min int NOT NULL, seats_max int NOT NULL, auto_assignable boolean NOT NULL, status text NOT NULL);
CREATE TABLE rep_table_combination_member (combination_id uuid NOT NULL, table_unit_id uuid NOT NULL,
                               PRIMARY KEY (combination_id, table_unit_id));
CREATE TABLE rep_business_day (id uuid PRIMARY KEY, restaurant_id uuid NOT NULL, business_date date NOT NULL,
                               status text NOT NULL, UNIQUE (restaurant_id, business_date));
CREATE TABLE rep_business_day_window (id uuid PRIMARY KEY, business_day_id uuid NOT NULL, name text NOT NULL,
                               opens_at timestamptz NOT NULL, closes_at timestamptz NOT NULL,
                               last_seating_at timestamptz NOT NULL, slot_mode text NOT NULL,
                               slot_interval_minutes int NOT NULL, max_covers_per_interval int);
CREATE TABLE rep_business_day_window_area (window_id uuid NOT NULL, area_id uuid NOT NULL, PRIMARY KEY (window_id, area_id));
CREATE TABLE rep_turn_time_rule (id uuid PRIMARY KEY, restaurant_id uuid NOT NULL, party_range int4range NOT NULL, minutes int NOT NULL);
CREATE TABLE rep_table_exception (business_day_id uuid NOT NULL, table_id uuid NOT NULL, kind text NOT NULL,
                               effective_from timestamptz, PRIMARY KEY (business_day_id, table_id));
```

### 3.2 Guests

```sql
CREATE TABLE guest (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL,
    user_id uuid,                                -- null for phone and walk-in guests
    full_name text NOT NULL,
    phone text, email citext, language text NOT NULL DEFAULT 'sr',
    tags text[] NOT NULL DEFAULT '{}',           -- 'VIP', 'alergija:orasi'
    note text,
    visits_count int NOT NULL DEFAULT 0,
    no_show_count int NOT NULL DEFAULT 0,
    last_visit_at timestamptz,
    marketing_opt_in boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_guest_phone ON guest (restaurant_id, phone);
CREATE INDEX ix_guest_email ON guest (restaurant_id, email);
CREATE INDEX ix_guest_user  ON guest (user_id) WHERE user_id IS NOT NULL;
```

### 3.3 Reservations and occupancy — the heart of the system

```sql
CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE reservation (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL,
    code text NOT NULL UNIQUE,                   -- 'RSV-8F3K2'
    business_date date NOT NULL,
    period tstzrange NOT NULL,                   -- [seating, seating + turn time)
    party_size int NOT NULL CHECK (party_size >= 1),
    turn_minutes int NOT NULL,
    status text NOT NULL CHECK (status IN
        ('REQUESTED','CONFIRMED','SEATED','COMPLETED','CANCELLED','NO_SHOW')),
    source text NOT NULL CHECK (source IN ('WEB','PHONE','WALK_IN','STAFF')),
    guest_id uuid REFERENCES guest(id),
    contact_name text NOT NULL,                  -- snapshot at booking time
    contact_phone text, contact_email citext,
    occasion text, guest_note text, staff_note text,
    created_by_user_id uuid,
    confirmed_at timestamptz, seated_at timestamptz, completed_at timestamptz,
    cancelled_at timestamptz, cancelled_by uuid, cancel_reason text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version int NOT NULL DEFAULT 0
);
CREATE INDEX ix_res_day    ON reservation (restaurant_id, business_date, status);
CREATE INDEX ix_res_period ON reservation USING gist (period);
CREATE INDEX ix_res_guest  ON reservation (guest_id);

CREATE TABLE reservation_table_unit (
    reservation_id uuid NOT NULL REFERENCES reservation(id) ON DELETE CASCADE,
    table_unit_id  uuid NOT NULL,
    PRIMARY KEY (reservation_id, table_unit_id)
);

CREATE TABLE table_occupancy (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL,
    table_unit_id uuid NOT NULL,
    period tstzrange NOT NULL,
    kind  text NOT NULL CHECK (kind IN ('RESERVATION','WALK_IN','BLOCK','MAINTENANCE')),
    state text NOT NULL DEFAULT 'ACTIVE' CHECK (state IN ('ACTIVE','RELEASED')),
    reservation_id uuid REFERENCES reservation(id),
    reason text,
    created_by uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    released_at timestamptz,
    CONSTRAINT ck_period_forward CHECK (lower(period) < upper(period)),
    CONSTRAINT ex_no_double_booking
        EXCLUDE USING gist (table_unit_id WITH =, period WITH &&) WHERE (state = 'ACTIVE')
);
CREATE INDEX ix_occ_lookup ON table_occupancy USING gist (restaurant_id, period) WHERE state = 'ACTIVE';
CREATE INDEX ix_occ_res    ON table_occupancy (reservation_id);
```

`ex_no_double_booking` is the single most important line in the schema. Two concurrent transactions booking the same unit for overlapping times cannot both commit — the second receives `23P01 exclusion_violation`, which the service maps to a `SLOT_TAKEN` domain error carrying alternative suggestions.

It also makes merge and divide fall out for free:

| Situation | Rows written |
|---|---|
| Party of 4 at one table | 1 occupancy row for `T12/whole` |
| Party of 9, tables merged | 2 rows — `T5/whole`, `T6/whole` — one reservation |
| Two couples on a divisible 12-top | 2 rows — `T20/A`, `T20/B` — two reservations |
| Table blocked for maintenance | 1 row, `kind = 'BLOCK'`, no reservation |

No branch in the booking code distinguishes them.

### 3.4 Availability query (the Postgres fallback and rebuild source)

```sql
SELECT u.id, u.table_id, u.seats
FROM rep_table_unit u
JOIN rep_dining_table t ON t.id = u.table_id AND t.status = 'ACTIVE'
WHERE u.restaurant_id = :restaurant
  AND u.status = 'ACTIVE'
  AND NOT EXISTS (
      SELECT 1 FROM table_occupancy o
      WHERE o.table_unit_id = u.id
        AND o.state = 'ACTIVE'
        AND o.period && tstzrange(:from, :to, '[)')
  );
```

This is what the projector runs to build a day document, and what a cold cache falls back to. The GiST index makes the `&&` test an index probe rather than a scan.

---

## 4. `reservario_ordering`

```sql
CREATE TABLE tax_rate (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL,
    name text NOT NULL,                       -- 'PDV 20%', 'PDV 10%'
    percent numeric(5,2) NOT NULL CHECK (percent >= 0),
    is_default boolean NOT NULL DEFAULT false,
    UNIQUE (restaurant_id, name)
);

CREATE TABLE menu (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL,
    name text NOT NULL,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('DRAFT','ACTIVE','ARCHIVED'))
);
CREATE TABLE menu_section (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    menu_id uuid NOT NULL REFERENCES menu(id) ON DELETE CASCADE,
    name text NOT NULL, display_order int NOT NULL DEFAULT 0
);
CREATE TABLE menu_item (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    section_id uuid NOT NULL REFERENCES menu_section(id),
    restaurant_id uuid NOT NULL,
    sku text, name text NOT NULL, description text,
    tax_rate_id uuid REFERENCES tax_rate(id),
    allergens text[] NOT NULL DEFAULT '{}',
    tags text[] NOT NULL DEFAULT '{}',          -- 'posno', 'vegetarijansko'
    prep_station text CHECK (prep_station IN ('KITCHEN','BAR','DESSERT')),
    available boolean NOT NULL DEFAULT true,
    display_order int NOT NULL DEFAULT 0,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','RETIRED')),
    UNIQUE (restaurant_id, sku)
);

CREATE TABLE price_list (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL,
    name text NOT NULL,                         -- 'Redovne cene', 'Dnevni meni'
    priority int NOT NULL DEFAULT 0,
    active_from date, active_to date,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','ARCHIVED')),
    UNIQUE (restaurant_id, name)
);
CREATE TABLE menu_item_price (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    menu_item_id uuid NOT NULL REFERENCES menu_item(id),
    price_list_id uuid NOT NULL REFERENCES price_list(id),
    amount numeric(12,2) NOT NULL CHECK (amount >= 0),
    currency char(3) NOT NULL DEFAULT 'RSD',
    valid_from timestamptz NOT NULL DEFAULT now(),
    valid_to timestamptz
);
CREATE INDEX ix_price_lookup ON menu_item_price (menu_item_id, price_list_id, valid_from DESC);

CREATE TABLE modifier_group (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL, name text NOT NULL,
    min_select int NOT NULL DEFAULT 0, max_select int NOT NULL DEFAULT 1,
    CHECK (max_select >= min_select)
);
CREATE TABLE modifier_option (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    group_id uuid NOT NULL REFERENCES modifier_group(id) ON DELETE CASCADE,
    name text NOT NULL, price_delta numeric(12,2) NOT NULL DEFAULT 0,
    display_order int NOT NULL DEFAULT 0
);
CREATE TABLE menu_item_modifier_group (
    menu_item_id uuid NOT NULL REFERENCES menu_item(id) ON DELETE CASCADE,
    group_id uuid NOT NULL REFERENCES modifier_group(id),
    required boolean NOT NULL DEFAULT false,
    PRIMARY KEY (menu_item_id, group_id)
);
```

### 4.1 Sessions, orders, bills, receipts

```sql
CREATE TABLE table_session (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL,
    reservation_id uuid,                        -- null for walk-ins
    guest_count int NOT NULL CHECK (guest_count >= 1),
    opened_by uuid NOT NULL, opened_at timestamptz NOT NULL DEFAULT now(),
    closed_at timestamptz,
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED','ABANDONED')),
    version int NOT NULL DEFAULT 0
);
CREATE TABLE table_session_unit (
    session_id uuid NOT NULL REFERENCES table_session(id) ON DELETE CASCADE,
    table_unit_id uuid NOT NULL,
    table_label text NOT NULL,                  -- snapshot
    PRIMARY KEY (session_id, table_unit_id)
);
CREATE INDEX ix_session_open ON table_session (restaurant_id) WHERE status = 'OPEN';

CREATE TABLE pos_order (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id uuid NOT NULL REFERENCES table_session(id),
    order_no int NOT NULL,
    server_user_id uuid NOT NULL,
    server_name text NOT NULL,                  -- snapshot
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED','VOID')),
    opened_at timestamptz NOT NULL DEFAULT now(), closed_at timestamptz,
    UNIQUE (session_id, order_no)
);

CREATE TABLE order_line (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id uuid NOT NULL REFERENCES pos_order(id) ON DELETE CASCADE,
    menu_item_id uuid,                          -- nullable: the item may be retired later
    item_name text NOT NULL,                    -- snapshot
    unit_price numeric(12,2) NOT NULL,          -- snapshot
    tax_percent numeric(5,2) NOT NULL,          -- snapshot
    quantity numeric(9,3) NOT NULL CHECK (quantity > 0),
    course_no int NOT NULL DEFAULT 1,
    status text NOT NULL DEFAULT 'ORDERED'
        CHECK (status IN ('ORDERED','FIRED','SERVED','VOID')),
    note text, void_reason text, voided_by uuid, voided_at timestamptz,
    created_by uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE order_line_modifier (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_line_id uuid NOT NULL REFERENCES order_line(id) ON DELETE CASCADE,
    modifier_option_id uuid,
    name text NOT NULL, price_delta numeric(12,2) NOT NULL      -- snapshots
);

CREATE TABLE discount (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid NOT NULL,
    session_id uuid REFERENCES table_session(id),
    order_line_id uuid REFERENCES order_line(id),
    kind text NOT NULL CHECK (kind IN ('PERCENT','AMOUNT')),
    value numeric(12,2) NOT NULL CHECK (value > 0),
    reason text NOT NULL,
    authorized_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_discount_target CHECK ((session_id IS NULL) <> (order_line_id IS NULL))
);

CREATE TABLE bill (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id uuid NOT NULL REFERENCES table_session(id),
    bill_no int NOT NULL,
    subtotal numeric(12,2) NOT NULL DEFAULT 0,
    discount_total numeric(12,2) NOT NULL DEFAULT 0,
    tax_total numeric(12,2) NOT NULL DEFAULT 0,
    service_charge numeric(12,2) NOT NULL DEFAULT 0,
    total numeric(12,2) NOT NULL DEFAULT 0,
    currency char(3) NOT NULL DEFAULT 'RSD',
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','SETTLED','VOID')),
    opened_at timestamptz NOT NULL DEFAULT now(), settled_at timestamptz,
    version int NOT NULL DEFAULT 0,
    UNIQUE (session_id, bill_no)
);
CREATE TABLE bill_line (
    bill_id uuid NOT NULL REFERENCES bill(id) ON DELETE CASCADE,
    order_line_id uuid NOT NULL REFERENCES order_line(id),
    quantity_share numeric(9,3) NOT NULL CHECK (quantity_share > 0),
    PRIMARY KEY (bill_id, order_line_id)
);

CREATE TABLE payment (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    bill_id uuid NOT NULL REFERENCES bill(id),
    method text NOT NULL CHECK (method IN ('CASH','CARD','VOUCHER')),
    amount numeric(12,2) NOT NULL CHECK (amount > 0),
    tendered numeric(12,2), change_given numeric(12,2),
    reference text,
    received_by uuid NOT NULL,
    status text NOT NULL DEFAULT 'CAPTURED' CHECK (status IN ('CAPTURED','VOIDED')),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE document_sequence (
    restaurant_id uuid NOT NULL,
    doc_type text NOT NULL,                     -- 'RECEIPT'
    year int NOT NULL,
    next_value bigint NOT NULL DEFAULT 1,
    PRIMARY KEY (restaurant_id, doc_type, year)
);

CREATE TABLE receipt (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    bill_id uuid NOT NULL UNIQUE REFERENCES bill(id),
    restaurant_id uuid NOT NULL,
    receipt_number text NOT NULL,               -- '2026-000042'
    issued_at timestamptz NOT NULL DEFAULT now(),
    issued_by uuid NOT NULL,
    document jsonb NOT NULL,                    -- the complete rendered receipt, frozen
    reprint_count int NOT NULL DEFAULT 0,
    UNIQUE (restaurant_id, receipt_number)
);
```

```sql
CREATE OR REPLACE FUNCTION bill_share_within_line() RETURNS trigger AS $$
DECLARE allocated numeric(9,3); ordered numeric(9,3);
BEGIN
    SELECT coalesce(sum(quantity_share),0) INTO allocated
      FROM bill_line WHERE order_line_id = NEW.order_line_id;
    SELECT quantity INTO ordered FROM order_line WHERE id = NEW.order_line_id;
    IF allocated > ordered THEN
        RAISE EXCEPTION 'bill lines allocate % of an order line with quantity %', allocated, ordered;
    END IF;
    RETURN NEW;
END; $$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_bill_share
    AFTER INSERT OR UPDATE ON bill_line
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION bill_share_within_line();
```

**Split bills** work through `bill_line.quantity_share`: a shared bottle of wine can go 0.5 on one bill and 0.5 on another. A trigger asserts that the shares of any `order_line` never exceed its `quantity`.

**Gapless receipt numbers** come from `document_sequence` read with `SELECT … FOR UPDATE` inside the issuing transaction. A database sequence would be faster but leaves gaps on rollback, which fiscal rules do not accept.

**Snapshots everywhere.** `item_name`, `unit_price`, `tax_percent`, `server_name`, `table_label`, and the whole `receipt.document` are frozen at write time. Retiring a menu item or renaming a table cannot rewrite history.

---

## 5. `reservario_timeline`

```sql
CREATE TABLE timeline_event (
    seq            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id             uuid NOT NULL UNIQUE,           -- event id; dedupe key for at-least-once delivery
    restaurant_id  uuid NOT NULL,
    stream_type    text NOT NULL CHECK (stream_type IN
                     ('RESERVATION','TABLE','SCHEDULE','ORDER','SESSION','SHIFT','RESTAURANT','USER')),
    stream_id      uuid NOT NULL,
    stream_seq     int  NOT NULL,
    event_type     text NOT NULL,                  -- 'reservation.seated', 'order.line.voided'
    occurred_at    timestamptz NOT NULL,
    recorded_at    timestamptz NOT NULL DEFAULT now(),
    actor_user_id  uuid,
    actor_snapshot jsonb NOT NULL,                 -- name + role at the time
    payload        jsonb NOT NULL,                 -- denormalised snapshot of what changed
    correlation_id uuid, causation_id uuid,
    UNIQUE (stream_type, stream_id, stream_seq)
);

CREATE INDEX ix_tl_restaurant ON timeline_event (restaurant_id, occurred_at DESC);
CREATE INDEX ix_tl_stream     ON timeline_event (stream_type, stream_id, stream_seq);
CREATE INDEX ix_tl_type       ON timeline_event (restaurant_id, event_type, occurred_at DESC);
CREATE INDEX ix_tl_payload    ON timeline_event USING gin (payload jsonb_path_ops);

CREATE OR REPLACE FUNCTION timeline_is_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'timeline_event is append-only (attempted %)', TG_OP;
END; $$ LANGUAGE plpgsql;

CREATE TRIGGER trg_timeline_immutable
    BEFORE UPDATE OR DELETE OR TRUNCATE ON timeline_event
    FOR EACH STATEMENT EXECUTE FUNCTION timeline_is_append_only();

REVOKE UPDATE, DELETE, TRUNCATE ON timeline_event FROM reservario_app;
```

Belt and braces: the application role lacks the privilege, and a trigger fires if the privilege is ever granted by mistake. Append-only is a property of the database, not a habit of the code.

The `payload` carries snapshots — table label, area, guest name, server name, prices — so retiring `T12` next year leaves the record of who sat there fully readable. A GIN index on the payload makes `"show me everything that ever touched table T12"` a real query.

Partitioning by month is deliberately **not** done now; the note is here so it is a considered omission rather than an oversight, and `seq` ordering makes it a mechanical change later.

## 5.1 `reservario_notification`

```sql
CREATE TABLE notification (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL,
    restaurant_id uuid,
    kind text NOT NULL CHECK (kind IN
        ('RESERVATION_CONFIRMED','RESERVATION_REMINDER','RESERVATION_CANCELLED',
         'RESERVATION_MODIFIED','TABLE_READY','RECEIPT_ISSUED','SHIFT_PUBLISHED','SYSTEM')),
    title text NOT NULL,
    body text NOT NULL,
    payload jsonb NOT NULL DEFAULT '{}',
    read_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_notif_unread ON notification (user_id, created_at DESC) WHERE read_at IS NULL;

CREATE TABLE email_message (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    to_address citext NOT NULL,
    template_key text NOT NULL,
    locale text NOT NULL DEFAULT 'sr',
    subject text NOT NULL,
    body_html text NOT NULL,
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','SENT','FAILED')),
    attempts int NOT NULL DEFAULT 0,
    last_error text,
    created_at timestamptz NOT NULL DEFAULT now(),
    sent_at timestamptz
);
CREATE INDEX ix_email_pending ON email_message (created_at) WHERE status = 'PENDING';

CREATE TABLE processed_event (event_id uuid PRIMARY KEY, topic text NOT NULL,
                              consumed_at timestamptz NOT NULL DEFAULT now());
```

Templates are Serbian by default (`locale = 'sr'`) with an English fallback, rendered from the event payload. Email sending is a queue with retries, not an inline call inside a consumer.

---

## 6. Shared infrastructure tables

Present, with identical shape, in every service that writes events:

```sql
CREATE TABLE outbox_event (
    id uuid PRIMARY KEY,
    aggregate_type text NOT NULL, aggregate_id uuid NOT NULL,
    event_type text NOT NULL, topic text NOT NULL,
    partition_key text NOT NULL,                 -- restaurant id
    payload bytea NOT NULL,                      -- serialised protobuf
    headers jsonb NOT NULL DEFAULT '{}',
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','PUBLISHED','FAILED')),
    attempts int NOT NULL DEFAULT 0, last_error text,
    created_at timestamptz NOT NULL DEFAULT now(), published_at timestamptz
);
CREATE INDEX ix_outbox_pending ON outbox_event (created_at) WHERE status = 'PENDING';

CREATE TABLE idempotency_record (
    key text PRIMARY KEY,
    user_id uuid NOT NULL, operation text NOT NULL,
    request_hash bytea NOT NULL,
    status text NOT NULL CHECK (status IN ('IN_PROGRESS','COMPLETED','FAILED')),
    response bytea,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL
);
CREATE INDEX ix_idem_expiry ON idempotency_record (expires_at);
```

The publisher claims work with `SELECT … WHERE status='PENDING' ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT 100`, so several instances drain the outbox concurrently without stepping on each other. A sweeper deletes expired idempotency records hourly — the previous project's unbounded-growth bug, fixed by design.

Replaying a request with the same `Idempotency-Key` but a different body returns `422 idempotency_key_reuse` rather than silently serving the first response; that is what `request_hash` is for.

---

## 7. MongoDB read model

Database `reservario_read`.

| Collection | `_id` | Purpose |
|---|---|---|
| `availability_day` | `{restaurantId}:{yyyy-MM-dd}` | The whole bookable day in one document |
| `reservation_view` | reservation id | Denormalised reservation for lists and search |
| `floor_state` | `{restaurantId}:{yyyy-MM-dd}` | Live table state for the staff floor view |
| `menu_view` | `{restaurantId}:{menuId}` | Menu with today's effective prices and modifiers resolved |

```jsonc
// availability_day
{ "_id": "b3…:2026-09-12", "restaurantId": "b3…", "date": "2026-09-12",
  "tz": "Europe/Belgrade", "open": true, "version": 47, "generatedAt": "2026-09-11T23:05:12Z",
  "windows": [ { "name": "Večera", "opensAt": "2026-09-12T16:00:00Z", "closesAt": "2026-09-12T22:00:00Z",
                 "lastSeatingAt": "2026-09-12T20:30:00Z", "slotMode": "FIXED",
                 "intervalMinutes": 15, "maxCoversPerInterval": 20 } ],
  "units": [ { "unitId": "u1", "tableId": "t1", "tableLabel": "T12", "area": "Bašta",
               "seats": 4, "combinable": true,
               "busy": [ { "from": "2026-09-12T17:00:00Z", "to": "2026-09-12T18:45:00Z" } ] } ],
  "combos": [ { "id": "c1", "label": "T5+T6", "unitIds": ["u5","u6"], "min": 5, "max": 10 } ],
  "grid": [ { "at": "2026-09-12T17:15:00Z", "coversBooked": 12,
              "offers": [ { "unitIds": ["u1"], "label": "T12", "seats": 4, "area": "Bašta" } ] } ] }
```

Indexes: `{restaurantId:1, date:1}`, `{"grid.at":1}` for slot lookups, `{restaurantId:1, date:1, status:1}` on `reservation_view`, plus a text index on guest name and phone for host search.

The `grid` is precomputed **per party size band** (1–2, 3–4, 5–6, 7+) rather than per exact size, keeping documents small while still answering the guest's question directly.

---

## 8. Redis keyspace

| Key | Type | TTL | Purpose |
|---|---|---|---|
| `avail:{restaurantId}:{date}` | string (JSON) | 120 s | Cached day document; deleted by the projector on change |
| `hold:{unitId}:{slotEpoch}` | string | 90 s | `SET NX PX 90000` — a soft hold while a guest fills the form |
| `perm:catalog:{permVer}` | hash | 1 h | role → permission map |
| `jwks` | string | 1 h | identity-service public keys |
| `rl:{ip}:{route}` | string counter | 60 s | Sliding-window rate limit at the gateway |
| `idem:{key}` | string | 24 h | Fast path in front of `idempotency_record` |
| `sse:{restaurantId}` | pub/sub channel | — | Live floor updates fanned out to every gateway instance |
| `denylist:{sid}` | string | ≤ token TTL | Immediate logout before the 10-minute access token expires |

Holds are a courtesy, never a guarantee. If Redis is unavailable, booking still works — the exclusion constraint is what actually prevents conflict.

---

## 9. What the schema refuses to allow

A list worth reading as a summary of the design:

1. Two reservations overlapping on one table unit — `ex_no_double_booking`.
2. One server rostered to two shifts at once — `shift` exclusion constraint.
3. Two servers covering the same table at the same moment — `staff_assignment` exclusion constraint.
4. Overlapping turn-time bands — `turn_time_rule` exclusion constraint.
5. A schedule rule that is `WEEKLY` yet carries a specific date — `ck_recurrence_shape`.
6. A business-day window that closes before it opens, or a last seating after closing.
7. A discount attached to both a session and a line — `ck_discount_target`.
8. A `GLOBAL` role assignment carrying a restaurant id — `ck_scope`.
9. Editing or deleting a timeline row — trigger plus revoked privilege.
10. A duplicate role assignment — `ux_assignment` with `NULLS NOT DISTINCT`.
