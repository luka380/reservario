ALTER TABLE notification DROP CONSTRAINT notification_kind_check;
ALTER TABLE notification ADD CONSTRAINT notification_kind_check CHECK (kind IN
    ('RESERVATION_CONFIRMED', 'RESERVATION_REMINDER', 'RESERVATION_CANCELLED', 'RESERVATION_MODIFIED',
     'TABLE_READY', 'RECEIPT_ISSUED', 'SHIFT_PUBLISHED', 'SHIFT_CANCELLED', 'SYSTEM'));

-- Where in the app a message leads, so that the bell is a way in and not only a list.
ALTER TABLE notification ADD COLUMN link text;

ALTER TABLE upcoming_reservation
    ADD COLUMN language text NOT NULL DEFAULT 'sr' CHECK (language IN ('sr', 'en'));
