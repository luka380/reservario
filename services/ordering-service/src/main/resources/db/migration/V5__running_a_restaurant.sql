-- Taken off the menu rather than deleted: last month's orders still name what they were.
ALTER TABLE menu_section
    ADD COLUMN status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED'));
ALTER TABLE modifier_group
    ADD COLUMN status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED'));
ALTER TABLE modifier_option
    ADD COLUMN status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED'));

-- A code is free again once the dish it belonged to is off the menu.
ALTER TABLE menu_item DROP CONSTRAINT menu_item_restaurant_id_sku_key;
CREATE UNIQUE INDEX ux_item_sku ON menu_item (restaurant_id, sku) WHERE status = 'ACTIVE';

-- Whether a choice has to be made is what the group's minimum says. The flag said it a second
-- time, and nothing that wrote it ever agreed with the group.
ALTER TABLE menu_item_modifier_group DROP COLUMN required;

-- One default rate per restaurant, for the dishes that name none.
UPDATE tax_rate SET is_default = false
WHERE is_default AND id NOT IN (
    SELECT DISTINCT ON (restaurant_id) id FROM tax_rate WHERE is_default ORDER BY restaurant_id, percent DESC, id
);
CREATE UNIQUE INDEX ux_default_tax ON tax_rate (restaurant_id) WHERE is_default;

-- A lunch menu is a weekday until four, a happy hour two hours of every evening.
ALTER TABLE price_list
    ADD COLUMN weekday_mask smallint CHECK (weekday_mask BETWEEN 1 AND 127),
    ADD COLUMN starts_at    time,
    ADD COLUMN ends_at      time,
    ADD CONSTRAINT ck_list_hours CHECK ((starts_at IS NULL) = (ends_at IS NULL) AND (starts_at IS NULL OR starts_at <> ends_at)),
    ADD CONSTRAINT ck_list_dates CHECK (active_to IS NULL OR active_from IS NULL OR active_to >= active_from);

-- Bumped by every change to a menu, in the same transaction; the Mongo copy carries the number
-- it was made from, so a stale one is recognised rather than served.
CREATE TABLE menu_revision (
    restaurant_id uuid PRIMARY KEY,
    revision      bigint NOT NULL DEFAULT 1
);

-- When the guests asked to pay, so the floor can see who is waiting.
ALTER TABLE table_session ADD COLUMN bill_requested_at timestamptz;

ALTER TABLE discount
    ADD COLUMN status     text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    ADD COLUMN revoked_by uuid,
    ADD COLUMN revoked_at timestamptz;

-- A third of a pizza is not 0.333 of one: three such bills owe different amounts. Six places
-- are enough for them to owe the same.
ALTER TABLE bill_line ALTER COLUMN quantity_share TYPE numeric(14, 6);
CREATE OR REPLACE FUNCTION bill_share_within_line() RETURNS trigger AS $$
DECLARE
    allocated numeric(14, 6);
    ordered   numeric(14, 6);
BEGIN
    SELECT coalesce(sum(quantity_share), 0) INTO allocated
      FROM bill_line WHERE order_line_id = NEW.order_line_id;
    SELECT quantity INTO ordered FROM order_line WHERE id = NEW.order_line_id;
    IF allocated > ordered THEN
        RAISE EXCEPTION 'bills allocate % of an order line with quantity %', allocated, ordered
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TABLE billing_settings (
    restaurant_id          uuid PRIMARY KEY,
    service_charge_percent numeric(5, 2) NOT NULL DEFAULT 0 CHECK (service_charge_percent BETWEEN 0 AND 30)
);

CREATE INDEX ix_payment_created ON payment (created_at);
CREATE INDEX ix_session_restaurant_opened ON table_session (restaurant_id, opened_at);

-- Read-only copies of what restaurant-service owns, written by the consumer and nothing else:
-- a receipt needs the restaurant's name, currency and time zone, and a table named in a
-- request has to be one of its own.
CREATE TABLE rep_restaurant (
    id           uuid PRIMARY KEY,
    name         text NOT NULL,
    timezone     text NOT NULL,
    currency     char(3) NOT NULL,
    address_line text,
    city         text
);

CREATE TABLE rep_table_unit (
    id            uuid PRIMARY KEY,
    table_id      uuid NOT NULL,
    restaurant_id uuid NOT NULL,
    label         text NOT NULL,
    status        text NOT NULL CHECK (status IN ('ACTIVE', 'RETIRED'))
);
CREATE INDEX ix_rep_unit_table ON rep_table_unit (table_id);
