-- Extensions are installed per database, not per schema, so they are pinned to public
-- and every schema on the search path can use them.
CREATE EXTENSION IF NOT EXISTS citext WITH SCHEMA public;
CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA public;

CREATE TABLE restaurant (
    id            uuid PRIMARY KEY,
    slug          citext      NOT NULL UNIQUE,
    name          text        NOT NULL,
    description   text,
    timezone      text        NOT NULL DEFAULT 'Europe/Belgrade',   -- IANA
    currency      char(3)     NOT NULL DEFAULT 'RSD',
    locale        text        NOT NULL DEFAULT 'sr-RS',
    phone         text,
    email         citext,
    website       text,
    address_line  text,
    city          text,
    country       char(2),
    latitude      numeric(9, 6),
    longitude     numeric(9, 6),
    booking_horizon_days int NOT NULL DEFAULT 60
                  CHECK (booking_horizon_days BETWEEN 1 AND 365),
    min_party_size int        NOT NULL DEFAULT 1,
    max_party_size int        NOT NULL DEFAULT 20,
    owner_user_id uuid        NOT NULL,
    status        text        NOT NULL DEFAULT 'DRAFT'
                  CHECK (status IN ('DRAFT', 'ACTIVE', 'SUSPENDED', 'RETIRED')),
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       int         NOT NULL DEFAULT 0,
    CONSTRAINT ck_party_bounds CHECK (min_party_size >= 1 AND max_party_size >= min_party_size)
);

CREATE TABLE dining_area (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    name          text NOT NULL,
    display_order int  NOT NULL DEFAULT 0,
    indoor        boolean NOT NULL DEFAULT true,
    smoking       boolean NOT NULL DEFAULT false,
    status        text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
    retired_at    timestamptz,
    UNIQUE (restaurant_id, name)
);

CREATE TABLE dining_table (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    area_id       uuid REFERENCES dining_area (id),
    label         text NOT NULL,
    seats_min     int  NOT NULL DEFAULT 1,
    seats_max     int  NOT NULL,
    shape         text NOT NULL DEFAULT 'RECTANGLE'
                  CHECK (shape IN ('RECTANGLE', 'ROUND', 'SQUARE', 'BOOTH', 'BAR')),
    pos_x         numeric(8, 2),
    pos_y         numeric(8, 2),
    width         numeric(8, 2),
    height        numeric(8, 2),
    rotation      numeric(5, 2) DEFAULT 0,
    combinable    boolean NOT NULL DEFAULT true,
    divisible     boolean NOT NULL DEFAULT false,
    status        text NOT NULL DEFAULT 'ACTIVE'
                  CHECK (status IN ('ACTIVE', 'OUT_OF_SERVICE', 'RETIRED')),
    out_of_service_reason text,
    retired_at    timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       int NOT NULL DEFAULT 0,
    UNIQUE (restaurant_id, label),
    CONSTRAINT ck_seats CHECK (seats_max >= seats_min AND seats_min >= 1)
);
CREATE INDEX ix_table_restaurant ON dining_table (restaurant_id) WHERE status <> 'RETIRED';

-- The atomic bookable piece. Every table has at least one; a divisible table has several.
-- Merge and divide are then the same operation on the same rows (ADR-0007).
CREATE TABLE table_unit (
    id            uuid PRIMARY KEY,
    table_id      uuid NOT NULL REFERENCES dining_table (id),
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    label         text NOT NULL,
    seats         int  NOT NULL CHECK (seats >= 1),
    display_order int  NOT NULL DEFAULT 0,
    status        text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
    UNIQUE (table_id, label)
);
CREATE INDEX ix_unit_table ON table_unit (table_id) WHERE status = 'ACTIVE';

CREATE TABLE table_combination (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    label         text NOT NULL,
    seats_min     int  NOT NULL,
    seats_max     int  NOT NULL,
    auto_assignable boolean NOT NULL DEFAULT true,
    status        text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
    UNIQUE (restaurant_id, label),
    CONSTRAINT ck_combination_seats CHECK (seats_max >= seats_min AND seats_min >= 1)
);

CREATE TABLE table_combination_member (
    combination_id uuid NOT NULL REFERENCES table_combination (id) ON DELETE CASCADE,
    table_unit_id  uuid NOT NULL REFERENCES table_unit (id),
    PRIMARY KEY (combination_id, table_unit_id)
);
