CREATE EXTENSION IF NOT EXISTS citext WITH SCHEMA public;

CREATE TABLE notification (
    id            uuid PRIMARY KEY,
    user_id       uuid        NOT NULL,
    restaurant_id uuid,
    kind          text        NOT NULL CHECK (kind IN
                  ('RESERVATION_CONFIRMED', 'RESERVATION_REMINDER', 'RESERVATION_CANCELLED',
                   'RESERVATION_MODIFIED', 'TABLE_READY', 'RECEIPT_ISSUED', 'SHIFT_PUBLISHED', 'SYSTEM')),
    title         text        NOT NULL,
    body          text        NOT NULL,
    payload       jsonb       NOT NULL DEFAULT '{}',
    read_at       timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_notif_unread ON notification (user_id, created_at DESC) WHERE read_at IS NULL;
CREATE INDEX ix_notif_user ON notification (user_id, created_at DESC);

-- Mail is queued, never sent inside a consumer: an SMTP server that is slow or down would
-- otherwise stall the partition and delay every other event behind it.
CREATE TABLE email_message (
    id          uuid PRIMARY KEY,
    to_address  citext      NOT NULL,
    template_key text       NOT NULL,
    locale      text        NOT NULL DEFAULT 'sr',
    subject     text        NOT NULL,
    body_html   text        NOT NULL,
    status      text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    attempts    int         NOT NULL DEFAULT 0,
    last_error  text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    sent_at     timestamptz
);
CREATE INDEX ix_email_pending ON email_message (created_at) WHERE status = 'PENDING';

-- One reminder per reservation, however many times the job runs.
CREATE TABLE reminder_sent (
    reservation_id uuid PRIMARY KEY,
    sent_at        timestamptz NOT NULL DEFAULT now()
);

-- Upcoming reservations the reminder job needs to know about, kept from the event stream.
CREATE TABLE upcoming_reservation (
    reservation_id uuid PRIMARY KEY,
    restaurant_id  uuid        NOT NULL,
    restaurant_name text,
    guest_user_id  uuid,
    contact_name   text        NOT NULL,
    contact_email  citext,
    code           text        NOT NULL,
    seating_at     timestamptz NOT NULL,
    party_size     int         NOT NULL,
    table_labels   text        NOT NULL DEFAULT '',
    status         text        NOT NULL
);
CREATE INDEX ix_upcoming_seating ON upcoming_reservation (seating_at) WHERE status = 'CONFIRMED';
