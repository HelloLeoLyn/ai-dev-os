ALTER TABLE projects ADD COLUMN IF NOT EXISTS delivery_mode VARCHAR(32);
UPDATE projects SET delivery_mode = 'LOCAL_ONLY' WHERE delivery_mode IS NULL;
ALTER TABLE projects ALTER COLUMN delivery_mode SET DEFAULT 'LOCAL_ONLY';
ALTER TABLE projects ALTER COLUMN delivery_mode SET NOT NULL;
