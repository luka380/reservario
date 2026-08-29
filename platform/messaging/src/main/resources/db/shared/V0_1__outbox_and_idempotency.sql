-- Infrastructure tables present, with identical shape, in every service that writes events.
-- Versioned 0.x so they always sort before a service's own migrations and can never
-- collide with them.

CREATE TABLE outbox_event (
    id             uuid PRIMARY KEY,
    aggregate_type text        NOT NULL,
    aggregate_id   uuid        NOT NULL,
    event_type     text        NOT NULL,
    topic          text        NOT NULL,
    partition_key  text        NOT NULL,   -- restaurant id: keeps a restaurant's events ordered
    payload        bytea       NOT NULL,   -- serialised protobuf
    headers        jsonb       NOT NULL DEFAULT '{}',
    status         text        NOT NULL DEFAULT 'PENDING'
                   CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    attempts       int         NOT NULL DEFAULT 0,
    last_error     text,
    created_at     timestamptz NOT NULL DEFAULT now(),
    published_at   timestamptz
);

-- The publisher only ever looks for pending work, so the index only covers pending work.
CREATE INDEX ix_outbox_pending ON outbox_event (created_at) WHERE status = 'PENDING';
CREATE INDEX ix_outbox_aggregate ON outbox_event (aggregate_type, aggregate_id);

CREATE TABLE idempotency_record (
    key          text PRIMARY KEY,
    user_id      uuid        NOT NULL,
    operation    text        NOT NULL,
    request_hash bytea       NOT NULL,   -- same key with a different body is a client bug, not a replay
    status       text        NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'FAILED')),
    response     bytea,
    created_at   timestamptz NOT NULL DEFAULT now(),
    expires_at   timestamptz NOT NULL
);

CREATE INDEX ix_idempotency_expiry ON idempotency_record (expires_at);

-- Delivery is at-least-once, so every consumer dedupes on the event id.
CREATE TABLE processed_event (
    event_id    uuid PRIMARY KEY,
    topic       text        NOT NULL,
    consumed_at timestamptz NOT NULL DEFAULT now()
);
