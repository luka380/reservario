-- Links sent to a mailbox: to choose a new password, and to show the address is really theirs.
-- Both are stored as SHA-256 of a 256-bit random value, used once, and expire.
ALTER TABLE password_reset_token ADD COLUMN created_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX ix_reset_user ON password_reset_token (user_id, created_at);

CREATE TABLE email_verification_token (
    id         uuid PRIMARY KEY,
    user_id    uuid        NOT NULL REFERENCES user_account (id) ON DELETE CASCADE,
    token_hash bytea       NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    used_at    timestamptz
);
CREATE INDEX ix_verification_user ON email_verification_token (user_id, created_at);

-- SHA-256 of the client's own id for the refresh that spent this token. Asking again with the
-- same id is a client that never got its answer; asking again without it is a stolen token.
ALTER TABLE refresh_token ADD COLUMN attempt_hash bytea;
