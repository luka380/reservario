-- The restaurant's name, so an email can say where the table is.
--
-- A reservation event carries a snapshot of the booking but not of the restaurant, and
-- calling restaurant-service to find out would put another service on the path of sending an
-- email — a confirmation that fails because an unrelated service is restarting is worse than
-- one that is slightly late.
--
-- So this service keeps its own copy, built from the events restaurant-service already
-- publishes. Same pattern as reservation-service's rep_* tables: written only by the
-- consumer, read constantly, and rebuildable by replaying the topic.
CREATE TABLE rep_restaurant (
    id         uuid PRIMARY KEY,
    name       text        NOT NULL,
    timezone   text        NOT NULL DEFAULT 'Europe/Belgrade',
    updated_at timestamptz NOT NULL DEFAULT now()
);
