-- A bill keeps the figures the guest was shown until something on it changes. Working them out
-- again whenever another part of the table is paid would move a cent under whoever pays next.
ALTER TABLE bill
    ADD COLUMN service_percent numeric(5, 2),
    ADD COLUMN priced_from     text;

-- What each share of a line comes to, kept for the same reason. Bills from before this are
-- filled in the next time they are read.
ALTER TABLE bill_line
    ADD COLUMN gross    numeric(12, 2),
    ADD COLUMN discount numeric(12, 2);
