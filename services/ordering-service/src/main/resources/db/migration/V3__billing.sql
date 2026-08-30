CREATE TABLE bill (
    id             uuid PRIMARY KEY,
    session_id     uuid NOT NULL REFERENCES table_session (id) ON DELETE CASCADE,
    bill_no        int  NOT NULL,
    subtotal       numeric(12, 2) NOT NULL DEFAULT 0,
    discount_total numeric(12, 2) NOT NULL DEFAULT 0,
    tax_total      numeric(12, 2) NOT NULL DEFAULT 0,
    service_charge numeric(12, 2) NOT NULL DEFAULT 0,
    total          numeric(12, 2) NOT NULL DEFAULT 0,
    currency       char(3) NOT NULL DEFAULT 'RSD',
    status         text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'SETTLED', 'VOID')),
    opened_at      timestamptz NOT NULL DEFAULT now(),
    settled_at     timestamptz,
    version        int  NOT NULL DEFAULT 0,
    UNIQUE (session_id, bill_no)
);

-- A share rather than a whole line, so a shared bottle can go half on each bill.
CREATE TABLE bill_line (
    bill_id        uuid NOT NULL REFERENCES bill (id) ON DELETE CASCADE,
    order_line_id  uuid NOT NULL REFERENCES order_line (id),
    quantity_share numeric(9, 3) NOT NULL CHECK (quantity_share > 0),
    PRIMARY KEY (bill_id, order_line_id)
);

-- Bills may not between them claim more of a line than was ordered.
CREATE OR REPLACE FUNCTION bill_share_within_line() RETURNS trigger AS $$
DECLARE
    allocated numeric(9, 3);
    ordered   numeric(9, 3);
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

-- Deferred, so a split that moves shares between bills is judged once the whole move is done.
CREATE CONSTRAINT TRIGGER trg_bill_share
    AFTER INSERT OR UPDATE ON bill_line
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION bill_share_within_line();

CREATE TABLE discount (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL,
    bill_id       uuid REFERENCES bill (id) ON DELETE CASCADE,
    order_line_id uuid REFERENCES order_line (id),
    kind          text NOT NULL CHECK (kind IN ('PERCENT', 'AMOUNT')),
    value         numeric(12, 2) NOT NULL CHECK (value > 0),
    reason        text NOT NULL,
    authorized_by uuid NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_discount_target CHECK ((bill_id IS NULL) <> (order_line_id IS NULL))
);

CREATE TABLE payment (
    id           uuid PRIMARY KEY,
    bill_id      uuid NOT NULL REFERENCES bill (id),
    method       text NOT NULL CHECK (method IN ('CASH', 'CARD', 'VOUCHER')),
    amount       numeric(12, 2) NOT NULL CHECK (amount > 0),
    tendered     numeric(12, 2),
    change_given numeric(12, 2),
    reference    text,
    received_by  uuid NOT NULL,
    status       text NOT NULL DEFAULT 'CAPTURED' CHECK (status IN ('CAPTURED', 'VOIDED')),
    created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_payment_bill ON payment (bill_id);

-- Receipt numbers must have no gaps, which a database sequence cannot promise: a rolled-back
-- transaction would consume a number and leave a hole. This row is locked instead.
CREATE TABLE document_sequence (
    restaurant_id uuid NOT NULL,
    doc_type      text NOT NULL,
    year          int  NOT NULL,
    next_value    bigint NOT NULL DEFAULT 1,
    PRIMARY KEY (restaurant_id, doc_type, year)
);

CREATE TABLE receipt (
    id             uuid PRIMARY KEY,
    bill_id        uuid NOT NULL UNIQUE REFERENCES bill (id),
    restaurant_id  uuid NOT NULL,
    receipt_number text NOT NULL,
    issued_at      timestamptz NOT NULL DEFAULT now(),
    issued_by      uuid NOT NULL,
    -- The rendered receipt, frozen. A reprint reproduces this rather than recomputing it,
    -- so a later price change cannot alter a receipt already handed to a guest.
    document       jsonb NOT NULL,
    reprint_count  int NOT NULL DEFAULT 0,
    UNIQUE (restaurant_id, receipt_number)
);
