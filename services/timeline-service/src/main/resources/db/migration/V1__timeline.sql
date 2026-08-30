-- The append-only record of everything that happened.
--
-- One table for the whole restaurant rather than a history table per service: reconstructing
-- an evening by merging five tables from five databases, with no common ordering, is not a
-- history anybody can read (ADR-0004).

CREATE TABLE timeline_event (
    seq            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id             uuid        NOT NULL UNIQUE,   -- the event id; the dedupe key
    restaurant_id  uuid        NOT NULL,
    stream_type    text        NOT NULL CHECK (stream_type IN
                   ('RESERVATION', 'TABLE', 'SCHEDULE', 'ORDER', 'SESSION', 'SHIFT', 'RESTAURANT', 'USER')),
    stream_id      uuid        NOT NULL,
    stream_seq     int         NOT NULL,
    event_type     text        NOT NULL,
    occurred_at    timestamptz NOT NULL,
    recorded_at    timestamptz NOT NULL DEFAULT now(),
    actor_user_id  uuid,
    -- Who did it, as they were called at the time. Looking the actor up later would show
    -- their current name, or nothing at all once they have left.
    actor_snapshot jsonb       NOT NULL DEFAULT '{}',
    -- A rendered line, written once. The wording of an entry from last year should not
    -- change because this year's code renders it differently.
    summary        text        NOT NULL,
    -- Everything the entry needs to stay readable: table labels, guest names, prices.
    payload        jsonb       NOT NULL DEFAULT '{}',
    correlation_id uuid,
    causation_id   uuid,
    UNIQUE (stream_type, stream_id, stream_seq)
);

CREATE INDEX ix_tl_restaurant ON timeline_event (restaurant_id, occurred_at DESC);
CREATE INDEX ix_tl_stream ON timeline_event (stream_type, stream_id, stream_seq);
CREATE INDEX ix_tl_type ON timeline_event (restaurant_id, event_type, occurred_at DESC);
CREATE INDEX ix_tl_actor ON timeline_event (actor_user_id, occurred_at DESC);
CREATE INDEX ix_tl_payload ON timeline_event USING gin (payload jsonb_path_ops);

-- Append-only is a property of the database, not a habit of the code.
--
-- Two locks, because either alone can be undone by accident: a privilege can be granted by a
-- well-meaning migration, and a trigger can be dropped. Note that a superuser bypasses the
-- privilege but not the trigger, which is why both exist.
CREATE OR REPLACE FUNCTION timeline_is_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'timeline_event is append-only (attempted %)', TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_timeline_no_update
    BEFORE UPDATE ON timeline_event
    FOR EACH STATEMENT EXECUTE FUNCTION timeline_is_append_only();

CREATE TRIGGER trg_timeline_no_delete
    BEFORE DELETE ON timeline_event
    FOR EACH STATEMENT EXECUTE FUNCTION timeline_is_append_only();

CREATE TRIGGER trg_timeline_no_truncate
    BEFORE TRUNCATE ON timeline_event
    FOR EACH STATEMENT EXECUTE FUNCTION timeline_is_append_only();

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'reservario_app') THEN
        EXECUTE 'REVOKE UPDATE, DELETE, TRUNCATE ON timeline_event FROM reservario_app';
    END IF;
END;
$$;
