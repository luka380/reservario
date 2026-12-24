-- Where an account moves to once this link is opened. Null for a link that only confirms the
-- address the account already has.
ALTER TABLE email_verification_token ADD COLUMN new_email citext;
