-- A restaurant that is being closed for good seats nobody until then. Its owner's page has asked,
-- and the news that it is closed is on its way.
CREATE TABLE seating_stop (
    restaurant_id uuid PRIMARY KEY,
    until         timestamptz NOT NULL
);
