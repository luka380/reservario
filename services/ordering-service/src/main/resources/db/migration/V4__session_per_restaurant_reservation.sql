-- Reservations belong to another service, so this one cannot tell whose an id is. Unique on the
-- reservation alone, a session opened at the wrong restaurant would have used up the one session
-- the right restaurant is allowed.
DROP INDEX ux_session_reservation;
CREATE UNIQUE INDEX ux_session_reservation
    ON table_session (restaurant_id, reservation_id) WHERE reservation_id IS NOT NULL;
