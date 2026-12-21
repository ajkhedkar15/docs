-- =====================================================================================================
-- EST_LE_MAPPING: the full config, one INSERT per transformation table. Same rows as 09_mapping_changes.sql.
-- EST (est_master) -> EMP (archer employee feed, latest snapshot, active) -> LE (legal_entity_master)
-- Writes (business_function_id, le_code) into est_legal_entity_mapping, evidence = distinct employee count.
-- Safe to re-run: step 0 deletes the job's old rows first. Ids are written explicitly (your tables have no default).
-- Change audit_foundational / aur_map_test below if your schemas differ.
-- =====================================================================================================

-- 0. Remove the old config of this job (children first)
DELETE FROM aur_transformation.transformation_join_condition
 WHERE join_id IN (SELECT id FROM aur_transformation.transformation_join_config WHERE job_code = 'EST_LE_MAPPING');
DELETE FROM aur_transformation.transformation_join_config   WHERE job_code = 'EST_LE_MAPPING';
DELETE FROM aur_transformation.transformation_column_config WHERE job_code = 'EST_LE_MAPPING';
DELETE FROM aur_transformation.transformation_filter_config WHERE job_code = 'EST_LE_MAPPING';
DELETE FROM aur_transformation.transformation_dependency    WHERE job_code = 'EST_LE_MAPPING';
DELETE FROM aur_transformation.transformation_source_config WHERE job_code = 'EST_LE_MAPPING';
DELETE FROM aur_transformation.transformation_job_config    WHERE job_code = 'EST_LE_MAPPING';

-- 1. transformation_job_config: the job (SYNC = deactivate pairs that are no longer produced)
INSERT INTO aur_transformation.transformation_job_config
 (job_code, module_code, entity_type, job_type, target_schema, target_table, business_key_column,
  load_mode, max_drop_percent, enabled, config_version, updated_at)
VALUES
 ('EST_LE_MAPPING', 'ATTRIBUTE_TAGGING', 'EST_LE', 'MAPPING', 'aur_map_test', 'est_legal_entity_mapping',
  '{business_function_id,le_code}', 'SYNC', 20, true, 1, CURRENT_TIMESTAMP);

-- 2. transformation_source_config: the 3 sources
INSERT INTO aur_transformation.transformation_source_config
 (id, job_code, alias, source_schema, source_table, role, business_key_column, latest_mode, snapshot_column, enabled, updated_at)
SELECT (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_source_config) + row_number() OVER (),
       v.*, true, CURRENT_TIMESTAMP
FROM (VALUES
 ('EST_LE_MAPPING', 'EST', 'aur_map_test',       'est_master',                   'DRIVER', NULL, 'ALL_ROWS',          NULL),
 ('EST_LE_MAPPING', 'EMP', 'audit_foundational', 'archer_or_employee_mapping_g', 'JOINED', NULL, 'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('EST_LE_MAPPING', 'LE',  'aur_map_test',       'legal_entity_master',          'JOINED', NULL, 'ALL_ROWS',          NULL)
) AS v(job_code, alias, source_schema, source_table, role, business_key_column, latest_mode, snapshot_column);

-- 3. transformation_join_config: EST -> EMP -> LE
INSERT INTO aur_transformation.transformation_join_config
 (id, job_code, join_ordinal, left_alias, right_alias, join_type, updated_at)
SELECT (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_join_config) + row_number() OVER (),
       v.*, CURRENT_TIMESTAMP
FROM (VALUES
 ('EST_LE_MAPPING', 1, 'EST', 'EMP', 'INNER'),
 ('EST_LE_MAPPING', 2, 'EMP', 'LE',  'INNER')
) AS v(job_code, join_ordinal, left_alias, right_alias, join_type);

-- 4. transformation_join_condition: one per join. TRIM_UPPER = plain equality (fast hash join).
--    Use LIST only if a column really holds 'a, b; c' lists: it calls match_keys per row and is much slower.
INSERT INTO aur_transformation.transformation_join_condition
 (id, join_id, left_column, right_column, normalize, left_format, right_format, updated_at)
SELECT (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_join_condition) + row_number() OVER (),
       j.id, v.left_column, v.right_column, 'TRIM_UPPER', NULL, NULL, CURRENT_TIMESTAMP
FROM (VALUES
 (1, 'est_service_id',   'service_id'),        -- EST.est_service_id = EMP.service_id
 (2, 'employee_le_code', 'le_code')            -- EMP.employee_le_code = LE.le_code
) AS v(join_ordinal, left_column, right_column)
JOIN aur_transformation.transformation_join_config j
  ON j.job_code = 'EST_LE_MAPPING' AND j.join_ordinal = v.join_ordinal;

-- 5. transformation_filter_config: active ESTs, active employees, active LEs
INSERT INTO aur_transformation.transformation_filter_config
 (id, job_code, source_alias, source_column, operator, filter_values, case_insensitive, updated_at)
SELECT (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_filter_config) + row_number() OVER (),
       v.*, true, CURRENT_TIMESTAMP
FROM (VALUES
 ('EST_LE_MAPPING', 'EST', 'is_active',       'EQ', '{true}'::text[]),
 ('EST_LE_MAPPING', 'EMP', 'employee_status', 'EQ', '{A}'::text[]),
 ('EST_LE_MAPPING', 'LE',  'is_active',       'EQ', '{true}'::text[])
) AS v(job_code, source_alias, source_column, operator, filter_values);

-- 6. transformation_column_config: the pair, plus evidence = JSON + count of distinct employees
INSERT INTO aur_transformation.transformation_column_config
 (id, job_code, source_alias, source_column, target_column, transform, constant_value, updated_at)
SELECT (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_column_config) + row_number() OVER (),
       v.*, CURRENT_TIMESTAMP
FROM (VALUES
 ('EST_LE_MAPPING', 'EST', 'est_business_func_id', 'business_function_id', 'DIRECT',   NULL),
 ('EST_LE_MAPPING', 'LE',  'le_code',              'le_code',              'DIRECT',   NULL),
 ('EST_LE_MAPPING', 'EMP', 'employee_id',          'evidence',             'EVIDENCE',
  '{"ruleCode": "EST_LE_MAPPING", "relationshipPath": "EST -> Employee -> Legal Entity", "source": "archer_or_employee_mapping_g"}')
) AS v(job_code, source_alias, source_column, target_column, transform, constant_value);

-- 7. transformation_dependency: run after the EST and LE masters
INSERT INTO aur_transformation.transformation_dependency (job_code, depends_on_job_code) VALUES
 ('EST_LE_MAPPING', 'EST_MASTER_LOAD'),
 ('EST_LE_MAPPING', 'LEGAL_ENTITY_MASTER_LOAD');
