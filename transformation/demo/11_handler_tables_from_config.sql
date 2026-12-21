-- Handlers no longer name any table in Java: every table they read or write comes from config.
-- A handler's lookup table is its job's one JOINED source that has no join. Run on your DB after 09.
-- Table and schema names below are copied from the existing config rows, not typed in.

-- ---------- 1. LE parent/child becomes its own job (target = le_parent_child_mapping) ----------
UPDATE aur_transformation.transformation_job_config SET handler_key = NULL
WHERE job_code = 'LEGAL_ENTITY_MASTER_LOAD' AND handler_key = 'le_parent_child';

DELETE FROM aur_transformation.transformation_column_config WHERE job_code = 'LE_PARENT_CHILD_MAPPING';
DELETE FROM aur_transformation.transformation_filter_config WHERE job_code = 'LE_PARENT_CHILD_MAPPING';
DELETE FROM aur_transformation.transformation_dependency WHERE job_code = 'LE_PARENT_CHILD_MAPPING';
DELETE FROM aur_transformation.transformation_source_config WHERE job_code = 'LE_PARENT_CHILD_MAPPING';
DELETE FROM aur_transformation.transformation_job_config WHERE job_code = 'LE_PARENT_CHILD_MAPPING';

-- Same target schema as the LE master; target table le_parent_child_mapping.
INSERT INTO aur_transformation.transformation_job_config
 (config_version, updated_at, job_code, module_code, entity_type, job_type, target_schema, target_table, business_key_column, load_mode, handler_key, enabled)
SELECT 1, CURRENT_TIMESTAMP, 'LE_PARENT_CHILD_MAPPING', module_code, 'LE_PARENT_CHILD', 'MAPPING', target_schema, 'le_parent_child_mapping',
       '{parent_le_code}', 'HANDLER', 'le_parent_child', true
FROM aur_transformation.transformation_job_config WHERE job_code = 'LEGAL_ENTITY_MASTER_LOAD';

-- DRIVER = the LE master's own driver (archer legal entities); MASTER = the LE master's target (lookup, no join).
INSERT INTO aur_transformation.transformation_source_config
 (enabled, updated_at, id, job_code, alias, source_schema, source_table, role, business_key_column, latest_mode, snapshot_column)
SELECT true, CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_source_config) + row_number() OVER (), x.*
FROM (SELECT 'LE_PARENT_CHILD_MAPPING', 'LE', source_schema, source_table, 'DRIVER', business_key_column, latest_mode, snapshot_column
      FROM aur_transformation.transformation_source_config WHERE job_code = 'LEGAL_ENTITY_MASTER_LOAD' AND role = 'DRIVER'
      UNION ALL
      SELECT 'LE_PARENT_CHILD_MAPPING', 'MASTER', target_schema, target_table, 'JOINED', NULL, 'ALL_ROWS', NULL
      FROM aur_transformation.transformation_job_config WHERE job_code = 'LEGAL_ENTITY_MASTER_LOAD') x;

INSERT INTO aur_transformation.transformation_column_config (updated_at, id, job_code, source_alias, source_column, target_column, transform)
SELECT CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_column_config) + row_number() OVER (), v.*
FROM (VALUES
('LE_PARENT_CHILD_MAPPING', 'LE', 'oracle_internal_number', 'parent_le_code', 'TRIM')
) AS v(job_code, source_alias, source_column, target_column, transform);

INSERT INTO aur_transformation.transformation_filter_config (case_insensitive, updated_at, id, job_code, source_alias, source_column, operator, filter_values)
SELECT true, CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_filter_config) + row_number() OVER (), v.*
FROM (VALUES
('LE_PARENT_CHILD_MAPPING', 'LE', 'company_status', 'EQ', '{ACTIVE}'::text[])
) AS v(job_code, source_alias, source_column, operator, filter_values);

INSERT INTO aur_transformation.transformation_dependency (job_code, depends_on_job_code)
VALUES ('LE_PARENT_CHILD_MAPPING', 'LEGAL_ENTITY_MASTER_LOAD');

-- ---------- 2. AE attributes: the AE table (FK parent) = AE master's target, as a lookup source ----------
DELETE FROM aur_transformation.transformation_source_config WHERE job_code = 'AE_ATTRIBUTE_LOAD' AND alias = 'AE';
INSERT INTO aur_transformation.transformation_source_config
 (enabled, updated_at, id, job_code, alias, source_schema, source_table, role, business_key_column, latest_mode, snapshot_column)
SELECT true, CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_source_config) + 1, 'AE_ATTRIBUTE_LOAD', 'AE', target_schema, target_table, 'JOINED', NULL, 'ALL_ROWS', NULL
FROM aur_transformation.transformation_job_config WHERE job_code = 'AE_MASTER_LOAD';
