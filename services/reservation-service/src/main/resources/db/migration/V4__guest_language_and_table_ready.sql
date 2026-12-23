-- What the guest reads, so that they are written to in it.
ALTER TABLE reservation
    ADD COLUMN language       text NOT NULL DEFAULT 'sr' CHECK (language IN ('sr', 'en')),
    ADD COLUMN table_ready_at timestamptz;

-- People who walk in now have a booking of their own, so a table is never held by a till alone.
UPDATE table_occupancy SET state = 'RELEASED', released_at = now()
WHERE state = 'ACTIVE' AND session_id IS NOT NULL AND reservation_id IS NULL;
DROP INDEX ix_occ_session;
ALTER TABLE table_occupancy DROP COLUMN session_id;
