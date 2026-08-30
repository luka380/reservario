CREATE EXTENSION IF NOT EXISTS citext WITH SCHEMA public;
CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA public;

-- The restaurant's own record of who eats there. A phone booking taken by a host is a
-- first-class guest with no account behind it.
CREATE TABLE guest (
    id             uuid PRIMARY KEY,
    restaurant_id  uuid NOT NULL,
    user_id        uuid,
    full_name      text NOT NULL,
    phone          text,
    email          citext,
    language       text NOT NULL DEFAULT 'sr',
    tags           text[] NOT NULL DEFAULT '{}',
    note           text,
    visits_count   int NOT NULL DEFAULT 0,
    no_show_count  int NOT NULL DEFAULT 0,
    last_visit_at  timestamptz,
    marketing_opt_in boolean NOT NULL DEFAULT false,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_guest_phone ON guest (restaurant_id, phone);
CREATE INDEX ix_guest_email ON guest (restaurant_id, email);
CREATE INDEX ix_guest_user ON guest (user_id) WHERE user_id IS NOT NULL;

CREATE TABLE reservation (
    id             uuid PRIMARY KEY,
    restaurant_id  uuid NOT NULL,
    code           text NOT NULL UNIQUE,          -- human-readable, e.g. RSV-8F3K2
    business_date  date NOT NULL,
    period         tstzrange NOT NULL,            -- [seating, seating + turn time)
    party_size     int  NOT NULL CHECK (party_size >= 1),
    turn_minutes   int  NOT NULL,
    status         text NOT NULL CHECK (status IN
                   ('REQUESTED', 'CONFIRMED', 'SEATED', 'COMPLETED', 'CANCELLED', 'NO_SHOW')),
    source         text NOT NULL CHECK (source IN ('WEB', 'PHONE', 'WALK_IN', 'STAFF')),
    guest_id       uuid REFERENCES guest (id),
    contact_name   text NOT NULL,
    contact_phone  text,
    contact_email  citext,
    occasion       text,
    guest_note     text,
    staff_note     text,
    created_by_user_id uuid,
    confirmed_at   timestamptz,
    seated_at      timestamptz,
    completed_at   timestamptz,
    cancelled_at   timestamptz,
    cancelled_by   uuid,
    cancel_reason  text,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    version        int NOT NULL DEFAULT 0
);
CREATE INDEX ix_res_day ON reservation (restaurant_id, business_date, status);
CREATE INDEX ix_res_period ON reservation USING gist (period);
CREATE INDEX ix_res_guest ON reservation (guest_id);

CREATE TABLE reservation_table_unit (
    reservation_id uuid NOT NULL REFERENCES reservation (id) ON DELETE CASCADE,
    table_unit_id  uuid NOT NULL,
    table_label    text NOT NULL,     -- snapshot: the table may be retired next year
    unit_label     text NOT NULL,
    PRIMARY KEY (reservation_id, table_unit_id)
);

-- The heart of the system.
--
-- Occupancy is stored as time ranges rather than slot rows, so a restaurant can offer fixed
-- 30-minute seatings or let a guest pick any time, without the storage caring which. The
-- exclusion constraint makes two overlapping active occupancies on one unit impossible:
-- concurrent bookings cannot both commit, and the loser gets 23P01 rather than a silent
-- double booking (ADR-0001).
CREATE TABLE table_occupancy (
    id             uuid PRIMARY KEY,
    restaurant_id  uuid NOT NULL,
    table_unit_id  uuid NOT NULL,
    period         tstzrange NOT NULL,
    kind           text NOT NULL CHECK (kind IN ('RESERVATION', 'WALK_IN', 'BLOCK', 'MAINTENANCE')),
    state          text NOT NULL DEFAULT 'ACTIVE' CHECK (state IN ('ACTIVE', 'RELEASED')),
    reservation_id uuid REFERENCES reservation (id),
    reason         text,
    created_by     uuid,
    created_at     timestamptz NOT NULL DEFAULT now(),
    released_at    timestamptz,
    -- NOT isempty is not redundant: for an empty range both bounds are null, so the
    -- comparison alone yields null and the check would pass.
    CONSTRAINT ck_period_forward CHECK (NOT isempty(period) AND lower(period) < upper(period)),
    CONSTRAINT ex_no_double_booking
        EXCLUDE USING gist (table_unit_id WITH =, period WITH &&) WHERE (state = 'ACTIVE')
);
CREATE INDEX ix_occ_lookup ON table_occupancy USING gist (restaurant_id, period) WHERE state = 'ACTIVE';
CREATE INDEX ix_occ_reservation ON table_occupancy (reservation_id);
CREATE INDEX ix_occ_unit ON table_occupancy (table_unit_id) WHERE state = 'ACTIVE';
