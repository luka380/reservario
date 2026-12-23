-- Five wrong passwords from anybody locked the account for its owner. Wrong guesses are counted
-- per account and address now, from the attempts themselves.
ALTER TABLE user_account DROP COLUMN failed_attempts, DROP COLUMN locked_until;
UPDATE user_account SET status = 'ACTIVE' WHERE status = 'LOCKED';
ALTER TABLE user_account DROP CONSTRAINT user_account_status_check;
ALTER TABLE user_account ADD CONSTRAINT user_account_status_check CHECK (status IN ('ACTIVE', 'DISABLED'));
