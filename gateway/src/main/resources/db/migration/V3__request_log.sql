CREATE TABLE request_log
(
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    api_key_id    BIGINT      NOT NULL REFERENCES api_keys (id),
    created_at    TIMESTAMPTZ NOT NULL, -- when the request reached the controller
    streaming     BOOLEAN     NOT NULL,
    outcome       TEXT        NOT NULL, -- ok | cancelled | upstream_error | rejected
    status        INT         NOT NULL, -- 200, 499 (client left), 502/504, 503
    max_tokens    INT,
    prompt_tokens INT,
    output_tokens INT,
    queue_wait_ms INT         NOT NULL,
    ttft_ms       INT,                  -- streaming only; includes queue wait (what the user feels)
    itl_ms        DOUBLE PRECISION,     -- streaming only; mean gap between tokens
    e2e_ms        INT         NOT NULL
);

CREATE INDEX request_log_created_at_idx ON request_log (created_at);