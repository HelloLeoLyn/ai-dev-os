ALTER TABLE execution_attempts
    ADD COLUMN IF NOT EXISTS route_snapshot JSONB;

ALTER TABLE execution_records
    ADD COLUMN IF NOT EXISTS route_snapshot JSONB;
