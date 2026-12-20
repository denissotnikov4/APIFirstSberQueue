CREATE TABLE IF NOT EXISTS conversions (
    id UUID PRIMARY KEY,
    status VARCHAR(16) NOT NULL,
    submitted_at TIMESTAMP(9) WITH TIME ZONE NOT NULL,
    completed_at TIMESTAMP(9) WITH TIME ZONE,
    json_result CLOB
);

CREATE TABLE IF NOT EXISTS outbox (
    id UUID PRIMARY KEY,
    event_type VARCHAR(64) NOT NULL,
    payload CLOB NOT NULL,
    created_at TIMESTAMP(9) WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
    published_at TIMESTAMP(9) WITH TIME ZONE
);

CREATE INDEX IF NOT EXISTS outbox_pending ON outbox (published_at, created_at, id);
