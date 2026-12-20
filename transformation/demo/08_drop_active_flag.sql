-- Mapping tables now use is_active + deactivated_on (like the masters). active_flag is removed.
-- Run once on your DB. Change aur_map_app if your schema differs.

-- est_legal_entity_mapping
-- 1. Copy the current state into is_active, so nothing changes for the app.
UPDATE aur_map_app.est_legal_entity_mapping
   SET is_active = active_flag,
       deactivated_on = CASE WHEN NOT active_flag THEN COALESCE(deactivated_on, NOW() AT TIME ZONE 'UTC') END
 WHERE is_active IS DISTINCT FROM active_flag;

-- 2. Drop the 2 indexes on active_flag, then the column.
DROP INDEX IF EXISTS aur_map_app.ix_est_legal_entity_mapping_active_bf;
DROP INDEX IF EXISTS aur_map_app.ix_est_legal_entity_mapping_active_le;
ALTER TABLE aur_map_app.est_legal_entity_mapping DROP COLUMN IF EXISTS active_flag;

-- 3. Same 2 lookups, on is_active (active rows by business function, active rows by legal entity).
CREATE INDEX IF NOT EXISTS ix_est_legal_entity_mapping_active_bf
    ON aur_map_app.est_legal_entity_mapping (business_function_id) WHERE is_active;
CREATE INDEX IF NOT EXISTS ix_est_legal_entity_mapping_active_le
    ON aur_map_app.est_legal_entity_mapping (le_code) WHERE is_active;

-- Any other MAPPING table: same 3 steps. It must have is_active, deactivated_on, last_updated_on, transformation_id:
-- ALTER TABLE aur_map_app.<table>
--     ADD COLUMN IF NOT EXISTS is_active         bool        NOT NULL DEFAULT true,
--     ADD COLUMN IF NOT EXISTS deactivated_on    timestamp   NULL,
--     ADD COLUMN IF NOT EXISTS last_updated_on   timestamp   NULL,
--     ADD COLUMN IF NOT EXISTS transformation_id varchar(36) NULL;
-- UPDATE aur_map_app.<table> SET is_active = active_flag WHERE is_active IS DISTINCT FROM active_flag;
-- ALTER TABLE aur_map_app.<table> DROP COLUMN IF EXISTS active_flag;
