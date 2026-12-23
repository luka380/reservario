-- A name is free again once whatever carried it is retired: a new T5 may stand where the old one
-- did, while last year's bookings still name the old one.
ALTER TABLE dining_area DROP CONSTRAINT dining_area_restaurant_id_name_key;
CREATE UNIQUE INDEX ux_area_name ON dining_area (restaurant_id, name) WHERE status <> 'RETIRED';

ALTER TABLE dining_table DROP CONSTRAINT dining_table_restaurant_id_label_key;
CREATE UNIQUE INDEX ux_table_label ON dining_table (restaurant_id, label) WHERE status <> 'RETIRED';

ALTER TABLE table_combination DROP CONSTRAINT table_combination_restaurant_id_label_key;
CREATE UNIQUE INDEX ux_combination_label ON table_combination (restaurant_id, label) WHERE status <> 'RETIRED';

ALTER TABLE service_section
    ADD COLUMN status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED'));
ALTER TABLE service_section DROP CONSTRAINT service_section_restaurant_id_name_key;
CREATE UNIQUE INDEX ux_section_name ON service_section (restaurant_id, name) WHERE status <> 'RETIRED';

-- An assignment that was taken back, or whose shift was cancelled, must not keep its tables from
-- being given to somebody else.
ALTER TABLE staff_assignment
    ADD COLUMN status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CANCELLED'));
UPDATE staff_assignment a SET status = 'CANCELLED'
FROM shift s WHERE s.id = a.shift_id AND s.status = 'CANCELLED';
ALTER TABLE staff_assignment DROP CONSTRAINT ex_one_server_per_scope;
ALTER TABLE staff_assignment ADD CONSTRAINT ex_one_server_per_scope
    EXCLUDE USING gist (scope_type WITH =, scope_id WITH =, period WITH &&) WHERE (status = 'ACTIVE');

CREATE INDEX ix_restaurant_owner ON restaurant (owner_user_id);
CREATE INDEX ix_shift_staff ON shift (staff_id, business_date);

-- Pictures for the public page. In the database because there are at most a handful per
-- restaurant, each small, and it leaves one thing to back up rather than two.
CREATE TABLE restaurant_photo (
    id            uuid PRIMARY KEY,
    restaurant_id uuid        NOT NULL REFERENCES restaurant (id),
    caption       text,
    content_type  text        NOT NULL CHECK (content_type IN ('image/jpeg', 'image/png', 'image/webp')),
    content       bytea       NOT NULL,
    status        text        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
    created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_photo_restaurant ON restaurant_photo (restaurant_id, created_at) WHERE status = 'ACTIVE';
