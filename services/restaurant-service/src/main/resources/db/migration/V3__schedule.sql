-- The scheduling engine. A special day is not a special mechanism: it is a DATE rule at a
-- higher priority than the weekly one, resolved by the same code path.

CREATE TABLE schedule_plan (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    name          text NOT NULL,          -- 'Redovni raspored', 'Leto 2026', 'Nova godina'
    priority      int  NOT NULL DEFAULT 0,
    active_from   date,
    active_to     date,
    status        text NOT NULL DEFAULT 'ACTIVE'
                  CHECK (status IN ('DRAFT', 'ACTIVE', 'ARCHIVED')),
    created_at    timestamptz NOT NULL DEFAULT now(),
    version       int NOT NULL DEFAULT 0,
    UNIQUE (restaurant_id, name)
);

CREATE TABLE schedule_rule (
    id           uuid PRIMARY KEY,
    plan_id      uuid NOT NULL REFERENCES schedule_plan (id) ON DELETE CASCADE,
    recurrence   text NOT NULL CHECK (recurrence IN ('DAILY', 'WEEKLY', 'DATE', 'DATE_RANGE')),
    weekday_mask smallint,       -- bit 0 = Monday … bit 6 = Sunday
    specific_date date,
    range_from   date,
    range_to     date,
    priority     int  NOT NULL DEFAULT 0,
    is_closed    boolean NOT NULL DEFAULT false,
    note         text,
    -- A rule cannot claim to be weekly and also name a single date.
    CONSTRAINT ck_recurrence_shape CHECK (
        (recurrence = 'DAILY'      AND weekday_mask IS NULL AND specific_date IS NULL AND range_from IS NULL)
     OR (recurrence = 'WEEKLY'     AND weekday_mask IS NOT NULL AND specific_date IS NULL AND range_from IS NULL)
     OR (recurrence = 'DATE'       AND specific_date IS NOT NULL AND weekday_mask IS NULL AND range_from IS NULL)
     OR (recurrence = 'DATE_RANGE' AND range_from IS NOT NULL AND range_to IS NOT NULL
                                    AND range_to >= range_from AND specific_date IS NULL)
    )
);
CREATE INDEX ix_rule_plan ON schedule_rule (plan_id);

CREATE TABLE service_window (
    id            uuid PRIMARY KEY,
    rule_id       uuid NOT NULL REFERENCES schedule_rule (id) ON DELETE CASCADE,
    name          text NOT NULL,          -- 'Ručak', 'Večera'
    opens_at      time NOT NULL,
    closes_at     time NOT NULL,
    crosses_midnight boolean NOT NULL DEFAULT false,
    slot_mode     text NOT NULL DEFAULT 'FIXED' CHECK (slot_mode IN ('FIXED', 'FLEXIBLE')),
    slot_interval_minutes int NOT NULL DEFAULT 30
                  CHECK (slot_interval_minutes BETWEEN 5 AND 240),
    last_seating_minutes_before_close int NOT NULL DEFAULT 60,
    max_covers_per_interval int,          -- kitchen pacing; null means unlimited
    display_order int NOT NULL DEFAULT 0
);
CREATE INDEX ix_window_rule ON service_window (rule_id);

CREATE TABLE service_window_area (
    window_id uuid NOT NULL REFERENCES service_window (id) ON DELETE CASCADE,
    area_id   uuid NOT NULL REFERENCES dining_area (id),
    PRIMARY KEY (window_id, area_id)
);

-- How long a party of a given size holds a table. Bands may not overlap, which the
-- exclusion constraint enforces rather than the application.
CREATE TABLE turn_time_rule (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    party_range   int4range NOT NULL,
    minutes       int NOT NULL CHECK (minutes BETWEEN 15 AND 480),
    CONSTRAINT ex_no_overlapping_bands
        EXCLUDE USING gist (restaurant_id WITH =, party_range WITH &&)
);

-- ---- materialised days ----------------------------------------------------

CREATE TABLE business_day (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    business_date date NOT NULL,
    source        text NOT NULL CHECK (source IN ('MATERIALIZED', 'OVERRIDE', 'TODAY_EDIT')),
    status        text NOT NULL CHECK (status IN ('OPEN', 'CLOSED')),
    resolved_rule_id uuid REFERENCES schedule_rule (id) ON DELETE SET NULL,
    note          text,
    generated_at  timestamptz NOT NULL DEFAULT now(),
    updated_by    uuid,
    version       int NOT NULL DEFAULT 0,
    UNIQUE (restaurant_id, business_date)
);
CREATE INDEX ix_business_day_range ON business_day (restaurant_id, business_date);

CREATE TABLE business_day_window (
    id              uuid PRIMARY KEY,
    business_day_id uuid NOT NULL REFERENCES business_day (id) ON DELETE CASCADE,
    name            text NOT NULL,
    -- Resolved to absolute instants in the restaurant's timezone at materialisation time,
    -- so a DST boundary is decided once rather than on every read.
    opens_at        timestamptz NOT NULL,
    closes_at       timestamptz NOT NULL,
    last_seating_at timestamptz NOT NULL,
    slot_mode       text NOT NULL,
    slot_interval_minutes int NOT NULL,
    max_covers_per_interval int,
    display_order   int NOT NULL DEFAULT 0,
    CONSTRAINT ck_window_bounds CHECK (closes_at > opens_at AND last_seating_at <= closes_at)
);
CREATE INDEX ix_bdw_day ON business_day_window (business_day_id);

CREATE TABLE business_day_window_area (
    window_id uuid NOT NULL REFERENCES business_day_window (id) ON DELETE CASCADE,
    area_id   uuid NOT NULL REFERENCES dining_area (id),
    PRIMARY KEY (window_id, area_id)
);

-- Staff closing a broken table for today, or opening one that is normally off-plan.
CREATE TABLE business_day_table_exception (
    id              uuid PRIMARY KEY,
    business_day_id uuid NOT NULL REFERENCES business_day (id) ON DELETE CASCADE,
    table_id        uuid NOT NULL REFERENCES dining_table (id),
    kind            text NOT NULL CHECK (kind IN ('CLOSED', 'ADDED')),
    effective_from  timestamptz,
    reason          text,
    created_by      uuid NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (business_day_id, table_id)
);
