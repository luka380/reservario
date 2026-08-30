CREATE TABLE staff_member (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    user_id       uuid NOT NULL,             -- identity-service user
    display_name  text NOT NULL,             -- snapshot, so a roster still reads correctly later
    position      text NOT NULL
                  CHECK (position IN ('SERVER', 'HOST', 'BARTENDER', 'MANAGER', 'CHEF')),
    hired_at      date,
    ended_at      date,
    status        text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'INACTIVE')),
    UNIQUE (restaurant_id, user_id)
);

-- Restaurant jargon: a "section" is the group of tables one server covers.
CREATE TABLE service_section (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    name          text NOT NULL,
    color         text,
    UNIQUE (restaurant_id, name)
);

CREATE TABLE service_section_table (
    section_id uuid NOT NULL REFERENCES service_section (id) ON DELETE CASCADE,
    table_id   uuid NOT NULL REFERENCES dining_table (id),
    PRIMARY KEY (section_id, table_id)
);

CREATE TABLE shift (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    staff_id      uuid NOT NULL REFERENCES staff_member (id),
    business_date date NOT NULL,
    period        tstzrange NOT NULL,
    position      text NOT NULL,
    status        text NOT NULL DEFAULT 'PLANNED'
                  CHECK (status IN ('PLANNED', 'PUBLISHED', 'CANCELLED')),
    created_at    timestamptz NOT NULL DEFAULT now(),
    -- Nobody is rostered twice at the same moment.
    CONSTRAINT ex_no_double_shift
        EXCLUDE USING gist (staff_id WITH =, period WITH &&) WHERE (status <> 'CANCELLED')
);
CREATE INDEX ix_shift_day ON shift (restaurant_id, business_date);

CREATE TABLE staff_assignment (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL REFERENCES restaurant (id),
    shift_id      uuid NOT NULL REFERENCES shift (id) ON DELETE CASCADE,
    scope_type    text NOT NULL CHECK (scope_type IN ('TABLE', 'AREA', 'SECTION')),
    scope_id      uuid NOT NULL,
    period        tstzrange NOT NULL,
    created_by    uuid NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    -- No table, area or section is covered by two people at once.
    CONSTRAINT ex_one_server_per_scope
        EXCLUDE USING gist (scope_type WITH =, scope_id WITH =, period WITH &&)
);
CREATE INDEX ix_assignment_shift ON staff_assignment (shift_id);
