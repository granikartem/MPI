CREATE TABLE audit_outbox (
    event_id varchar(24) PRIMARY KEY,
    payload text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT current_timestamp
);

CREATE INDEX audit_outbox_created_idx ON audit_outbox (created_at, event_id);
