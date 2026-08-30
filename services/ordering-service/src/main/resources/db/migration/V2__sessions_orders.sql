-- The life of a seated party: opened when they sit, closed when they have paid.
CREATE TABLE table_session (
    id             uuid PRIMARY KEY,
    restaurant_id  uuid NOT NULL,
    reservation_id uuid,                    -- absent for a walk-in
    guest_count    int  NOT NULL CHECK (guest_count >= 1),
    opened_by      uuid NOT NULL,
    opened_at      timestamptz NOT NULL DEFAULT now(),
    closed_at      timestamptz,
    status         text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED', 'ABANDONED')),
    version        int  NOT NULL DEFAULT 0
);
CREATE INDEX ix_session_open ON table_session (restaurant_id) WHERE status = 'OPEN';
-- One reservation seats one party: a redelivered 'seated' event must not open a second session.
CREATE UNIQUE INDEX ux_session_reservation ON table_session (reservation_id) WHERE reservation_id IS NOT NULL;

CREATE TABLE table_session_unit (
    session_id    uuid NOT NULL REFERENCES table_session (id) ON DELETE CASCADE,
    table_unit_id uuid NOT NULL,
    table_label   text NOT NULL,            -- snapshot
    PRIMARY KEY (session_id, table_unit_id)
);

CREATE TABLE pos_order (
    id             uuid PRIMARY KEY,
    session_id     uuid NOT NULL REFERENCES table_session (id) ON DELETE CASCADE,
    order_no       int  NOT NULL,
    server_user_id uuid NOT NULL,
    server_name    text NOT NULL,           -- snapshot: the server may leave
    status         text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED', 'VOID')),
    opened_at      timestamptz NOT NULL DEFAULT now(),
    closed_at      timestamptz,
    UNIQUE (session_id, order_no)
);

-- Every price and name is frozen onto the line at the moment of ordering.
CREATE TABLE order_line (
    id           uuid PRIMARY KEY,
    order_id     uuid NOT NULL REFERENCES pos_order (id) ON DELETE CASCADE,
    menu_item_id uuid,                       -- nullable: the item may be retired later
    item_name    text NOT NULL,
    unit_price   numeric(12, 2) NOT NULL CHECK (unit_price >= 0),
    tax_percent  numeric(5, 2) NOT NULL,
    quantity     numeric(9, 3) NOT NULL CHECK (quantity > 0),
    course_no    int  NOT NULL DEFAULT 1,
    status       text NOT NULL DEFAULT 'ORDERED'
                 CHECK (status IN ('ORDERED', 'FIRED', 'SERVED', 'VOID')),
    note         text,
    void_reason  text,
    voided_by    uuid,
    voided_at    timestamptz,
    created_by   uuid NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_void_has_reason CHECK (status <> 'VOID' OR void_reason IS NOT NULL)
);
CREATE INDEX ix_line_order ON order_line (order_id);

CREATE TABLE order_line_modifier (
    id                 uuid PRIMARY KEY,
    order_line_id      uuid NOT NULL REFERENCES order_line (id) ON DELETE CASCADE,
    modifier_option_id uuid,
    name               text NOT NULL,        -- snapshots again
    price_delta        numeric(12, 2) NOT NULL DEFAULT 0
);
CREATE INDEX ix_line_modifier ON order_line_modifier (order_line_id);
