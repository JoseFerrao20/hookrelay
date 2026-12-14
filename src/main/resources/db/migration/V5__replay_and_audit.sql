ALTER TABLE deliveries DROP CONSTRAINT uq_deliveries_event_endpoint;
ALTER TABLE deliveries ADD COLUMN replay_of UUID REFERENCES deliveries (id);
ALTER TABLE deliveries ADD COLUMN attempt_offset INTEGER NOT NULL DEFAULT 0;
CREATE UNIQUE INDEX uq_deliveries_original ON deliveries (event_id, endpoint_id)
    WHERE replay_of IS NULL;
CREATE INDEX idx_deliveries_event_endpoint ON deliveries (event_id, endpoint_id);
CREATE INDEX idx_deliveries_replay_of ON deliveries (replay_of);

CREATE TABLE audit_log (
    id          UUID PRIMARY KEY,
    occurred_at TIMESTAMPTZ  NOT NULL,
    actor       VARCHAR(100) NOT NULL,
    action      VARCHAR(50)  NOT NULL,
    target_type VARCHAR(30)  NOT NULL,
    target_id   UUID,
    request_id  VARCHAR(64),
    details     JSONB        NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX idx_audit_log_occurred ON audit_log (occurred_at DESC);
CREATE INDEX idx_audit_log_target ON audit_log (target_type, target_id);
CREATE INDEX idx_audit_log_action ON audit_log (action, occurred_at DESC);
