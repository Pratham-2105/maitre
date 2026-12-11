CREATE TABLE api_keys (
                          id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                          name        TEXT        NOT NULL,
                          key_prefix  TEXT        NOT NULL,
                          key_hash    CHAR(64)    NOT NULL UNIQUE,  -- SHA-256 hex of the full key; the key itself is never stored
                          created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
                          revoked_at  TIMESTAMPTZ
);