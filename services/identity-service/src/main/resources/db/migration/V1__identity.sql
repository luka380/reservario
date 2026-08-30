CREATE EXTENSION IF NOT EXISTS citext WITH SCHEMA public;

CREATE TABLE user_account (
    id              uuid PRIMARY KEY,
    email           citext      NOT NULL UNIQUE,
    phone           text,
    display_name    text        NOT NULL,
    status          text        NOT NULL DEFAULT 'ACTIVE'
                    CHECK (status IN ('ACTIVE', 'LOCKED', 'DISABLED')),
    email_verified  boolean     NOT NULL DEFAULT false,
    failed_attempts int         NOT NULL DEFAULT 0,
    locked_until    timestamptz,
    last_login_at   timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    version         int         NOT NULL DEFAULT 0
);

-- Separate from user_account so a credential can be rotated, replaced or supplemented
-- (a second factor, a different algorithm) without touching identity.
CREATE TABLE credential (
    user_id       uuid PRIMARY KEY REFERENCES user_account (id) ON DELETE CASCADE,
    algorithm     text        NOT NULL DEFAULT 'argon2id',
    password_hash text        NOT NULL,
    must_change   boolean     NOT NULL DEFAULT false,
    updated_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE permission (
    id          uuid PRIMARY KEY,
    key         text NOT NULL UNIQUE,    -- 'reservation:cancel'
    resource    text NOT NULL,
    action      text NOT NULL,
    description text NOT NULL
);

CREATE TABLE role (
    id               uuid PRIMARY KEY,
    key              text    NOT NULL UNIQUE,   -- 'MANAGER'
    name             text    NOT NULL,
    description      text    NOT NULL,
    is_system        boolean NOT NULL DEFAULT true,
    assignable_scope text    NOT NULL CHECK (assignable_scope IN ('GLOBAL', 'RESTAURANT', 'BOTH'))
);

CREATE TABLE role_permission (
    role_id       uuid NOT NULL REFERENCES role (id) ON DELETE CASCADE,
    permission_id uuid NOT NULL REFERENCES permission (id) ON DELETE CASCADE,
    PRIMARY KEY (role_id, permission_id)
);

-- The same person can be a manager at one restaurant and a server at another.
CREATE TABLE user_role_assignment (
    id         uuid PRIMARY KEY,
    user_id    uuid        NOT NULL REFERENCES user_account (id) ON DELETE CASCADE,
    role_id    uuid        NOT NULL REFERENCES role (id),
    scope_type text        NOT NULL CHECK (scope_type IN ('GLOBAL', 'RESTAURANT')),
    scope_id   uuid,
    granted_by uuid REFERENCES user_account (id),
    granted_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz,
    CONSTRAINT ck_scope CHECK ((scope_type = 'GLOBAL') = (scope_id IS NULL))
);

-- NULLS NOT DISTINCT so a duplicate GLOBAL assignment (scope_id null) is caught too.
CREATE UNIQUE INDEX ux_assignment
    ON user_role_assignment (user_id, role_id, scope_type, scope_id) NULLS NOT DISTINCT;
CREATE INDEX ix_assignment_scope ON user_role_assignment (scope_id, role_id);

CREATE TABLE refresh_token (
    id            uuid PRIMARY KEY,
    user_id       uuid        NOT NULL REFERENCES user_account (id) ON DELETE CASCADE,
    family_id     uuid        NOT NULL,
    token_hash    bytea       NOT NULL UNIQUE,   -- sha256; the raw value is never stored
    issued_at     timestamptz NOT NULL DEFAULT now(),
    expires_at    timestamptz NOT NULL,
    used_at       timestamptz,
    revoked_at    timestamptz,
    revoke_reason text,
    replaced_by   uuid REFERENCES refresh_token (id),
    user_agent    text,
    ip            inet
);
CREATE INDEX ix_refresh_family ON refresh_token (family_id) WHERE revoked_at IS NULL;
CREATE INDEX ix_refresh_expiry ON refresh_token (expires_at);
CREATE INDEX ix_refresh_user ON refresh_token (user_id);

CREATE TABLE signing_key (
    kid             text PRIMARY KEY,
    algorithm       text        NOT NULL DEFAULT 'RS256',
    public_key_pem  text        NOT NULL,
    private_key_enc bytea       NOT NULL,   -- sealed with KEY_ENCRYPTION_SECRET
    active          boolean     NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    retires_at      timestamptz
);

CREATE TABLE password_reset_token (
    id         uuid PRIMARY KEY,
    user_id    uuid  NOT NULL REFERENCES user_account (id) ON DELETE CASCADE,
    token_hash bytea NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    used_at    timestamptz
);

CREATE TABLE login_attempt (
    id           uuid PRIMARY KEY,
    email        citext      NOT NULL,
    succeeded    boolean     NOT NULL,
    ip           inet,
    user_agent   text,
    attempted_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_login_attempt ON login_attempt (email, attempted_at DESC);

-- Bumped whenever role_permission changes. Rides in the access token and keys the
-- Redis catalogue, so one change invalidates every cached copy at once.
CREATE TABLE permission_version (
    id         boolean PRIMARY KEY DEFAULT true CHECK (id),
    version    int         NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO permission_version (id, version) VALUES (true, 1);
