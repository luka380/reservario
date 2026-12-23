-- A walk-in holds its table through the session ordering-service opened for it.
ALTER TABLE table_occupancy ADD COLUMN session_id uuid;
CREATE INDEX ix_occ_session ON table_occupancy (session_id) WHERE state = 'ACTIVE' AND session_id IS NOT NULL;

-- Wrong guesses at the contact behind a booking code. In the database rather than in Redis, so
-- that restarting or losing the cache does not hand out a fresh set of guesses.
CREATE TABLE booking_lookup_attempt (
    code           text PRIMARY KEY,
    attempts       int NOT NULL,
    window_started timestamptz NOT NULL
);
