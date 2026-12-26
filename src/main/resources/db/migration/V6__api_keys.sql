-- API keys managed at runtime (E10). Only the SHA-256 hash of a key is stored, never the key.
CREATE TABLE api_keys (
    id           UUID PRIMARY KEY,
    name         VARCHAR(40)  NOT NULL,
    role         VARCHAR(10)  NOT NULL,   -- 'API' or 'ADMIN'
    key_hash     CHAR(64)     NOT NULL,   -- lowercase hex SHA-256 of the full key
    key_prefix   VARCHAR(16)  NOT NULL,   -- e.g. 'hrk_Ab3dE9', for display
    description  VARCHAR(200),
    created_at   TIMESTAMPTZ  NOT NULL,
    created_by   VARCHAR(100) NOT NULL,
    expires_at   TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ,
    revoked_by   VARCHAR(100),
    last_used_at TIMESTAMPTZ,
    CONSTRAINT uq_api_keys_name UNIQUE (name),
    CONSTRAINT uq_api_keys_hash UNIQUE (key_hash),
    CONSTRAINT ck_api_keys_role CHECK (role IN ('API', 'ADMIN'))
);
CREATE INDEX idx_api_keys_created ON api_keys (created_at DESC, id DESC);
