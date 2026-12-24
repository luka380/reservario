-- When each day opened and closed, copied from restaurant-service by the consumer and nothing
-- else. What is paid after midnight belongs to the evening, and only the hours say when that ends.
-- A day that is closed has neither.
CREATE TABLE rep_business_day (
    restaurant_id uuid NOT NULL,
    business_date date NOT NULL,
    opens_at      timestamptz,
    closes_at     timestamptz,
    PRIMARY KEY (restaurant_id, business_date)
);
