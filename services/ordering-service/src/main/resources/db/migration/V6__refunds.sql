-- Money given back is a fact of its own. The payment stays what it was: it did happen, and the
-- day it was taken on has been counted.
CREATE TABLE refund (
    id          uuid PRIMARY KEY,
    payment_id  uuid NOT NULL REFERENCES payment (id),
    amount      numeric(12, 2) NOT NULL CHECK (amount > 0),
    reason      text NOT NULL CHECK (length(trim(reason)) > 0),
    refunded_by uuid NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_refund_payment ON refund (payment_id);
CREATE INDEX ix_refund_created ON refund (created_at);

CREATE OR REPLACE FUNCTION refund_within_payment() RETURNS trigger AS $$
BEGIN
    IF (SELECT sum(amount) FROM refund WHERE payment_id = NEW.payment_id)
       > (SELECT amount FROM payment WHERE id = NEW.payment_id) THEN
        RAISE EXCEPTION 'more is given back than was paid' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_refund_within_payment
    AFTER INSERT ON refund
    FOR EACH ROW EXECUTE FUNCTION refund_within_payment();

CREATE INDEX ix_receipt_issued ON receipt (restaurant_id, issued_at);
