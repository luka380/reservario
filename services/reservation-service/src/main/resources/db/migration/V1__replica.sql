-- A read-only replica of restaurant-service's data, maintained solely by the Kafka consumer.
--
-- It exists because the exclusion constraint that prevents double booking has to live in the
-- same database as the occupancy rows, so the booking transaction cannot call another service
-- to find out what tables exist (ADR-0006). Everything here is prefixed rep_ so nobody
-- mistakes it for data this service owns.

CREATE TABLE rep_restaurant (
    id                   uuid PRIMARY KEY,
    name                 text    NOT NULL,
    timezone             text    NOT NULL,
    currency             char(3) NOT NULL DEFAULT 'RSD',
    booking_horizon_days int     NOT NULL DEFAULT 60,
    min_party_size       int     NOT NULL DEFAULT 1,
    max_party_size       int     NOT NULL DEFAULT 20,
    status               text    NOT NULL DEFAULT 'ACTIVE',
    updated_at           timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE rep_dining_area (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL,
    name          text NOT NULL,
    status        text NOT NULL DEFAULT 'ACTIVE'
);

CREATE TABLE rep_dining_table (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL,
    area_id       uuid,
    label         text NOT NULL,
    seats_min     int  NOT NULL,
    seats_max     int  NOT NULL,
    combinable    boolean NOT NULL DEFAULT true,
    divisible     boolean NOT NULL DEFAULT false,
    status        text NOT NULL DEFAULT 'ACTIVE'
);
CREATE INDEX ix_rep_table_restaurant ON rep_dining_table (restaurant_id) WHERE status = 'ACTIVE';

CREATE TABLE rep_table_unit (
    id            uuid PRIMARY KEY,
    table_id      uuid NOT NULL,
    restaurant_id uuid NOT NULL,
    label         text NOT NULL,
    seats         int  NOT NULL,
    status        text NOT NULL DEFAULT 'ACTIVE'
);
CREATE INDEX ix_rep_unit_restaurant ON rep_table_unit (restaurant_id) WHERE status = 'ACTIVE';

CREATE TABLE rep_table_combination (
    id              uuid PRIMARY KEY,
    restaurant_id   uuid NOT NULL,
    label           text NOT NULL,
    seats_min       int  NOT NULL,
    seats_max       int  NOT NULL,
    auto_assignable boolean NOT NULL DEFAULT true,
    status          text NOT NULL DEFAULT 'ACTIVE'
);

CREATE TABLE rep_table_combination_member (
    combination_id uuid NOT NULL,
    table_unit_id  uuid NOT NULL,
    PRIMARY KEY (combination_id, table_unit_id)
);

CREATE TABLE rep_business_day (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL,
    business_date date NOT NULL,
    status        text NOT NULL,
    UNIQUE (restaurant_id, business_date)
);

CREATE TABLE rep_business_day_window (
    id                    uuid PRIMARY KEY,
    business_day_id       uuid NOT NULL REFERENCES rep_business_day (id) ON DELETE CASCADE,
    name                  text NOT NULL,
    opens_at              timestamptz NOT NULL,
    closes_at             timestamptz NOT NULL,
    last_seating_at       timestamptz NOT NULL,
    slot_mode             text NOT NULL,
    slot_interval_minutes int  NOT NULL,
    max_covers_per_interval int
);
CREATE INDEX ix_rep_window_day ON rep_business_day_window (business_day_id);

CREATE TABLE rep_business_day_window_area (
    window_id uuid NOT NULL REFERENCES rep_business_day_window (id) ON DELETE CASCADE,
    area_id   uuid NOT NULL,
    PRIMARY KEY (window_id, area_id)
);

CREATE TABLE rep_table_exception (
    business_day_id uuid NOT NULL REFERENCES rep_business_day (id) ON DELETE CASCADE,
    table_id        uuid NOT NULL,
    kind            text NOT NULL,
    effective_from  timestamptz,
    PRIMARY KEY (business_day_id, table_id)
);

CREATE TABLE rep_turn_time_rule (
    restaurant_id uuid NOT NULL,
    party_range   int4range NOT NULL,
    minutes       int NOT NULL,
    PRIMARY KEY (restaurant_id, party_range)
);
