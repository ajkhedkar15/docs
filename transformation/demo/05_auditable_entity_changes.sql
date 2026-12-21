-- AE_MASTER_LOAD as a plain config job (no handler). Run these on your DB.
-- Change aur_map_test to your target schema if it differs.

-- 1. Two optional job_config columns: a status column SYNC also sets when it deactivates a row.
--    (Needed by the V2 JobConfig entity; Hibernate validate fails without them.)
ALTER TABLE aur_transformation.transformation_job_config
    ADD COLUMN IF NOT EXISTS inactive_status_column varchar(63)  NULL,
    ADD COLUMN IF NOT EXISTS inactive_status_value  varchar(100) NULL;

-- 1b. column_config: allow the 2 new transforms. FALLBACK keeps its fallback column in constant_value.
ALTER TABLE aur_transformation.transformation_column_config
    DROP CONSTRAINT IF EXISTS transformation_column_config_transform_check,
    DROP CONSTRAINT IF EXISTS ck_column_input;
ALTER TABLE aur_transformation.transformation_column_config
    ADD CONSTRAINT transformation_column_config_transform_check CHECK ("transform" IN (
        'DIRECT', 'TRIM', 'NULLIF_EMPTY', 'UPPER', 'LOWER', 'REMOVE_COMMAS', 'YES_NO', 'CONSTANT', 'NOT_BLANK',
        'SPLIT_ARRAY', 'FALLBACK')),
    ADD CONSTRAINT ck_column_input CHECK (
        ("transform" = 'CONSTANT' AND constant_value IS NOT NULL AND source_alias IS NULL AND source_column IS NULL)
        OR ("transform" = 'FALLBACK' AND source_alias IS NOT NULL AND source_column IS NOT NULL
            AND constant_value IS NOT NULL)
        OR ("transform" NOT IN ('CONSTANT', 'FALLBACK') AND source_alias IS NOT NULL AND source_column IS NOT NULL
            AND constant_value IS NULL));

-- 2. auditable_entity: defaults for columns the engine does not write, and the 4 columns it manages.
ALTER TABLE aur_map_test.auditable_entity
    ALTER COLUMN id SET DEFAULT gen_random_uuid(),
    ALTER COLUMN recommendation_count SET DEFAULT 0,
    ADD COLUMN IF NOT EXISTS is_active         bool        NOT NULL DEFAULT true,
    ADD COLUMN IF NOT EXISTS last_updated_on   timestamp   NULL,
    ADD COLUMN IF NOT EXISTS transformation_id varchar(36) NULL,
    ADD COLUMN IF NOT EXISTS deactivated_on    timestamp   NULL;
-- Rows already inactive by status should be inactive by flag too.
UPDATE aur_map_test.auditable_entity SET is_active = false WHERE UPPER(TRIM(ae_status)) = 'INACTIVE';

-- 3. The job: key is the pair, SYNC, max 20% drop, and ae_status = 'Inactive' on deactivation.
UPDATE aur_transformation.transformation_job_config
   SET business_key_column = '{ae_id,ae_internal_id}',
       load_mode = 'SYNC',
       max_drop_percent = 20,
       handler_key = NULL,
       inactive_status_column = 'ae_status',
       inactive_status_value = 'Inactive'
 WHERE job_code = 'AE_MASTER_LOAD';

-- 4. Columns: blank ae_desc falls back to ae_name; ae_owner_name "A, B" becomes {A,B}.
UPDATE aur_transformation.transformation_column_config
   SET transform = 'FALLBACK', constant_value = 'ae_name'
 WHERE job_code = 'AE_MASTER_LOAD' AND target_column = 'ae_desc';

INSERT INTO aur_transformation.transformation_column_config (updated_at, id, job_code, source_alias, source_column, target_column, transform)
SELECT CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_column_config) + row_number() OVER (), 'AE_MASTER_LOAD', 'AE', 'ae_owner_name', 'ae_owner', 'SPLIT_ARRAY'
WHERE NOT EXISTS (SELECT 1 FROM aur_transformation.transformation_column_config
                  WHERE job_code = 'AE_MASTER_LOAD' AND target_column = 'ae_owner');

-- 5. Then remove AE_MASTER_LOAD from transformation.v2.excluded-jobs in application.yml.
