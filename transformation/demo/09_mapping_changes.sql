-- =====================================================================================================
-- Recommendation mappings as config only (no handler, no Java per type).
-- Run once on the app database. Safe to re-run: it deletes and re-inserts the full config of these 5 jobs.
--
--   EST_LE_MAPPING            EST -> Employee -> Legal Entity
--   EST_APPLICATION_MAPPING   Application -> AIW -> Employee -> EST
--   EST_MODEL_MAPPING         Model -> RMG model owners (names) -> Employee -> EST
--   EST_THIRD_PARTY_MAPPING   TPRM engagement -> engagement manager -> Employee -> EST
--   RISK_UNIT_RISK_MAPPING    Risk Unit -> shared risk instances -> L3 Risk
--
-- Two generic features do all the work:
--   1. join_condition.normalize = LIST: each side is read as a list ("a, b; c" or one value), split into
--      values, and the join matches on any shared value. Every join below uses it, so a column can hold one
--      value today and a comma list tomorrow without a change. left_format / right_format say what each side
--      holds: VALUE, EMPLOYEE_ID, EMAIL, FIRST_LAST, LAST_FIRST, FIRST_ONLY or LAST_ONLY.
--   2. column_config.transform = EVIDENCE: constant_value holds the fixed JSON (ruleCode, relationshipPath,
--      source) and the engine adds "count" = distinct values of source_column behind each row.
--      The rows are grouped by business_key_column, so each (EST, target) pair is written once.
-- Rule for every attribute source: latest row per key (latest_mode PER_KEY_LATEST on as_of_date).
-- =====================================================================================================

-- ---------- 1. One DB function used by LIST joins ----------

-- match_keys(value, format, match_on): the keys one side of a LIST join is matched on.
--   VALUE / EMPLOYEE_ID / EMAIL : split on ',' or ';', trimmed, upper-cased       ('101; 102' -> {101,102})
--   FIRST_LAST                  : 'John A. Smith, Jane Doe' -> {JOHN SMITH, JANE DOE} (middle names ignored)
--   LAST_FIRST                  : 'Smith, John A.; Doe, Jane' -> {JOHN SMITH, JANE DOE} (list separator is ';' only)
--   FIRST_ONLY / LAST_ONLY      : the column holds just a first / last name
-- match_on (chosen by the engine from both sides' formats): FULL = first + last, FIRST or LAST only.
CREATE OR REPLACE FUNCTION aur_transformation.match_keys(value text, format text, match_on text)
RETURNS text[] LANGUAGE sql IMMUTABLE AS $$
    SELECT COALESCE(array_agg(DISTINCT k) FILTER (WHERE k <> ''), '{}')
    FROM (
        SELECT CASE
                   WHEN format NOT IN ('FIRST_LAST', 'LAST_FIRST', 'FIRST_ONLY', 'LAST_ONLY') THEN item
                   WHEN match_on = 'FIRST' THEN first_name
                   WHEN match_on = 'LAST' THEN last_name
                   ELSE first_name || ' ' || last_name
               END AS k
        FROM (
            SELECT item,
                   CASE format WHEN 'LAST_FIRST' THEN split_part(TRIM(split_part(item, ',', 2)), ' ', 1)
                               WHEN 'LAST_ONLY' THEN NULL
                               ELSE split_part(item, ' ', 1) END AS first_name,
                   CASE format WHEN 'LAST_FIRST' THEN TRIM(split_part(item, ',', 1))
                               WHEN 'FIRST_ONLY' THEN NULL
                               ELSE regexp_replace(item, '^.* ', '') END AS last_name
            FROM (SELECT TRIM(regexp_replace(UPPER(REPLACE(part, '.', '')), '\s+', ' ', 'g')) AS item
                  FROM regexp_split_to_table(COALESCE(value, ''),
                                             CASE WHEN format = 'LAST_FIRST' THEN ';' ELSE '[,;]' END) AS part) parts
            WHERE item <> ''
        ) names
    ) keys
$$;

-- ---------- 2. Allow the new config values ----------

-- left_format / right_format: what each side of a LIST join holds (NULL = VALUE).
ALTER TABLE aur_transformation.transformation_join_condition
    ADD COLUMN IF NOT EXISTS left_format  varchar(20) NULL,
    ADD COLUMN IF NOT EXISTS right_format varchar(20) NULL,
    DROP CONSTRAINT IF EXISTS transformation_join_condition_normalize_check,
    ADD CONSTRAINT transformation_join_condition_normalize_check
        CHECK ("normalize" IN ('NONE', 'TRIM', 'TRIM_UPPER', 'TRIM_LOWER', 'TEXT', 'LIST')),
    DROP CONSTRAINT IF EXISTS ck_join_condition_format,
    ADD CONSTRAINT ck_join_condition_format CHECK (
        COALESCE(left_format, 'VALUE') IN ('VALUE', 'EMPLOYEE_ID', 'EMAIL', 'FIRST_LAST', 'LAST_FIRST', 'FIRST_ONLY', 'LAST_ONLY')
        AND COALESCE(right_format, 'VALUE') IN ('VALUE', 'EMPLOYEE_ID', 'EMAIL', 'FIRST_LAST', 'LAST_FIRST', 'FIRST_ONLY', 'LAST_ONLY'));

ALTER TABLE aur_transformation.transformation_column_config
    DROP CONSTRAINT IF EXISTS transformation_column_config_transform_check,
    ADD CONSTRAINT transformation_column_config_transform_check CHECK ("transform" IN (
        'DIRECT', 'TRIM', 'NULLIF_EMPTY', 'UPPER', 'LOWER', 'REMOVE_COMMAS', 'YES_NO', 'CONSTANT', 'NOT_BLANK',
        'SPLIT_ARRAY', 'FALLBACK', 'EVIDENCE')),
    DROP CONSTRAINT IF EXISTS ck_column_input,
    ADD CONSTRAINT ck_column_input CHECK (
        ("transform" = 'CONSTANT' AND constant_value IS NOT NULL AND source_alias IS NULL AND source_column IS NULL)
        OR ("transform" IN ('FALLBACK', 'EVIDENCE') AND source_alias IS NOT NULL AND source_column IS NOT NULL
            AND constant_value IS NOT NULL)
        OR ("transform" NOT IN ('CONSTANT', 'FALLBACK', 'EVIDENCE') AND source_alias IS NOT NULL
            AND source_column IS NOT NULL AND constant_value IS NULL));

-- ---------- 3. Mapping tables (skipped when they already exist; they use is_active / deactivated_on) ----------
-- Create them in the same schema as est_legal_entity_mapping: change aur_map_test below if yours differs.
-- If a table already exists with active_flag, run the template at the end of 08_drop_active_flag.sql on it.

CREATE TABLE IF NOT EXISTS aur_map_test.est_legal_entity_mapping (
    id                   int8          GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    business_function_id text          NOT NULL,
    le_code              varchar(255)  NOT NULL,
    evidence             jsonb         NULL,
    transformation_id    varchar(36)   NOT NULL,
    created_at           timestamptz   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_updated_on      timestamp     NULL,
    is_active            bool          NOT NULL DEFAULT true,
    deactivated_on       timestamp     NULL,
    CONSTRAINT uq_est_le_pair UNIQUE (business_function_id, le_code));

CREATE TABLE IF NOT EXISTS aur_map_test.est_application_mapping (
    id                   int8          GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    business_function_id text          NOT NULL,
    app_code             varchar(255)  NOT NULL,
    evidence             jsonb         NULL,
    transformation_id    varchar(36)   NOT NULL,
    created_at           timestamptz   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_updated_on      timestamp     NULL,
    is_active            bool          NOT NULL DEFAULT true,
    deactivated_on       timestamp     NULL,
    CONSTRAINT uq_est_application_pair UNIQUE (business_function_id, app_code));

CREATE TABLE IF NOT EXISTS aur_map_test.est_model_mapping (
    id                   int8          GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    business_function_id text          NOT NULL,
    model_id             varchar(255)  NOT NULL,
    evidence             jsonb         NULL,
    transformation_id    varchar(36)   NOT NULL,
    created_at           timestamptz   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_updated_on      timestamp     NULL,
    is_active            bool          NOT NULL DEFAULT true,
    deactivated_on       timestamp     NULL,
    CONSTRAINT uq_est_model_pair UNIQUE (business_function_id, model_id));

CREATE TABLE IF NOT EXISTS aur_map_test.est_third_party_mapping (
    id                   int8          GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    business_function_id text          NOT NULL,
    engagement_id        varchar(255)  NOT NULL,
    evidence             jsonb         NULL,
    transformation_id    varchar(36)   NOT NULL,
    created_at           timestamptz   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_updated_on      timestamp     NULL,
    is_active            bool          NOT NULL DEFAULT true,
    deactivated_on       timestamp     NULL,
    CONSTRAINT uq_est_third_party_pair UNIQUE (business_function_id, engagement_id));

CREATE TABLE IF NOT EXISTS aur_map_test.risk_unit_risk_mapping (
    id                   int8          GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    risk_unit_code       varchar(100)  NOT NULL,
    risk_code            varchar(100)  NOT NULL,
    evidence             jsonb         NULL,
    transformation_id    varchar(36)   NOT NULL,
    created_at           timestamptz   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_updated_on      timestamp     NULL,
    is_active            bool          NOT NULL DEFAULT true,
    deactivated_on       timestamp     NULL,
    CONSTRAINT uq_risk_unit_risk_pair UNIQUE (risk_unit_code, risk_code));

-- Tables that already existed (e.g. with active_flag): add the engine's columns, copy active_flag into
-- is_active and drop it, and add the unique pair the load's ON CONFLICT needs. Safe to re-run.
DO $$
DECLARE
    m record;
BEGIN
    FOR m IN SELECT * FROM (VALUES
        ('est_legal_entity_mapping', 'business_function_id, le_code'),
        ('est_application_mapping', 'business_function_id, app_code'),
        ('est_model_mapping',       'business_function_id, model_id'),
        ('est_third_party_mapping', 'business_function_id, engagement_id'),
        ('risk_unit_risk_mapping',  'risk_unit_code, risk_code')) AS v(tbl, pair)
    LOOP
        EXECUTE format('ALTER TABLE aur_map_test.%I
            ADD COLUMN IF NOT EXISTS is_active         bool        NOT NULL DEFAULT true,
            ADD COLUMN IF NOT EXISTS deactivated_on    timestamp   NULL,
            ADD COLUMN IF NOT EXISTS last_updated_on   timestamp   NULL,
            ADD COLUMN IF NOT EXISTS evidence          jsonb       NULL,
            ADD COLUMN IF NOT EXISTS transformation_id varchar(36) NULL', m.tbl);
        IF EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = 'aur_map_test' AND table_name = m.tbl AND column_name = 'active_flag') THEN
            EXECUTE format('UPDATE aur_map_test.%I SET is_active = active_flag', m.tbl);
            EXECUTE format('ALTER TABLE aur_map_test.%I DROP COLUMN active_flag', m.tbl);
        END IF;
        EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS %I ON aur_map_test.%I (%s)', 'uq_' || m.tbl || '_pair', m.tbl, m.pair);
    END LOOP;
END $$;

-- ---------- 4. Config of the 5 jobs ----------

-- Start clean for the 5 jobs: children first (join conditions go with their joins).
DELETE FROM aur_transformation.transformation_join_config WHERE job_code IN ('EST_LE_MAPPING', 'EST_APPLICATION_MAPPING', 'EST_MODEL_MAPPING', 'EST_THIRD_PARTY_MAPPING', 'RISK_UNIT_RISK_MAPPING');
DELETE FROM aur_transformation.transformation_column_config WHERE job_code IN ('EST_LE_MAPPING', 'EST_APPLICATION_MAPPING', 'EST_MODEL_MAPPING', 'EST_THIRD_PARTY_MAPPING', 'RISK_UNIT_RISK_MAPPING');
DELETE FROM aur_transformation.transformation_filter_config WHERE job_code IN ('EST_LE_MAPPING', 'EST_APPLICATION_MAPPING', 'EST_MODEL_MAPPING', 'EST_THIRD_PARTY_MAPPING', 'RISK_UNIT_RISK_MAPPING');
DELETE FROM aur_transformation.transformation_dependency WHERE job_code IN ('EST_LE_MAPPING', 'EST_APPLICATION_MAPPING', 'EST_MODEL_MAPPING', 'EST_THIRD_PARTY_MAPPING', 'RISK_UNIT_RISK_MAPPING');
DELETE FROM aur_transformation.transformation_source_config WHERE job_code IN ('EST_LE_MAPPING', 'EST_APPLICATION_MAPPING', 'EST_MODEL_MAPPING', 'EST_THIRD_PARTY_MAPPING', 'RISK_UNIT_RISK_MAPPING');
DELETE FROM aur_transformation.transformation_job_config WHERE job_code IN ('EST_LE_MAPPING', 'EST_APPLICATION_MAPPING', 'EST_MODEL_MAPPING', 'EST_THIRD_PARTY_MAPPING', 'RISK_UNIT_RISK_MAPPING');

-- Target schema = the schema of EST_MASTER_LOAD's target (copied from config, not typed in).
INSERT INTO aur_transformation.transformation_job_config
 (config_version, updated_at, job_code, module_code, entity_type, job_type, target_schema, target_table, business_key_column, load_mode, max_drop_percent, enabled)
SELECT 1, CURRENT_TIMESTAMP, v.job_code, 'ATTRIBUTE_TAGGING', v.entity_type, 'MAPPING', le.target_schema, v.target_table, v.business_key, 'SYNC', 20, true
FROM aur_transformation.transformation_job_config le, (VALUES
 ('EST_LE_MAPPING',          'EST_LE',          'est_legal_entity_mapping', '{business_function_id,le_code}'::text[]),
 ('EST_APPLICATION_MAPPING', 'EST_APPLICATION', 'est_application_mapping', '{business_function_id,app_code}'::text[]),
 ('EST_MODEL_MAPPING',       'EST_MODEL',       'est_model_mapping',       '{business_function_id,model_id}'::text[]),
 ('EST_THIRD_PARTY_MAPPING', 'EST_THIRD_PARTY', 'est_third_party_mapping', '{business_function_id,engagement_id}'::text[]),
 ('RISK_UNIT_RISK_MAPPING',  'RISK_UNIT_RISK',  'risk_unit_risk_mapping',  '{risk_unit_code,risk_code}'::text[])
) AS v(job_code, entity_type, target_table, business_key)
WHERE le.job_code = 'EST_MASTER_LOAD';

-- Sources. The source schema is written once, in "src" below: change it there if yours differs.
-- Master tables are read from the schema of EST_MASTER_LOAD's target (copied from config).
-- Masters are the DRIVER and read as they are (ALL_ROWS).
-- Attribute sources: latest row per key (PER_KEY_LATEST on as_of_date).
-- Employee mapping: its latest complete snapshot (all rows of the max as_of_date), so an employee with
-- several L4 business function ids keeps all of them.
WITH src AS (SELECT 'audit_foundational'::text AS schema_name,
                    (SELECT target_schema FROM aur_transformation.transformation_job_config
                     WHERE job_code = 'EST_MASTER_LOAD') AS master_schema)
INSERT INTO aur_transformation.transformation_source_config
 (enabled, updated_at, id, job_code, alias, source_schema, source_table, role, business_key_column, latest_mode, snapshot_column)
SELECT true, CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_source_config) + row_number() OVER (), v.job_code, v.alias, CASE WHEN v.is_source THEN src.schema_name ELSE src.master_schema END,
       v.source_table, v.role, v.business_key_column, v.latest_mode, v.snapshot_column
FROM src, (VALUES
 ('EST_LE_MAPPING',          'EST',  false, 'est_master',                    'DRIVER', NULL,                    'ALL_ROWS',          NULL),
 ('EST_LE_MAPPING',          'EMP',  true,  'archer_or_employee_mapping_g',  'JOINED', NULL,                    'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('EST_LE_MAPPING',          'LE',   false, 'legal_entity_master',           'JOINED', NULL,                    'ALL_ROWS',          NULL),

 ('EST_APPLICATION_MAPPING', 'APP',  false, 'application_master',            'DRIVER', NULL,                    'ALL_ROWS',          NULL),
 ('EST_APPLICATION_MAPPING', 'AIW',  true,  'snow_aiw_applications_g',       'JOINED', 'application_code',      'PER_KEY_LATEST',    'as_of_date'),
 ('EST_APPLICATION_MAPPING', 'EMP',  true,  'archer_or_employee_mapping_g',  'JOINED', NULL,                    'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('EST_APPLICATION_MAPPING', 'EST',  false, 'est_master',                    'JOINED', NULL,                    'ALL_ROWS',          NULL),

 ('EST_MODEL_MAPPING',       'MODEL', false, 'model_master',                 'DRIVER', NULL,                    'ALL_ROWS',          NULL),
 ('EST_MODEL_MAPPING',       'RMG',   true,  'rmg_model_inventory_g',        'JOINED', 'model_id',              'PER_KEY_LATEST',    'as_of_date'),
 ('EST_MODEL_MAPPING',       'EMP',   true,  'archer_or_employee_mapping_g', 'JOINED', NULL,                    'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('EST_MODEL_MAPPING',       'EST',   false, 'est_master',                   'JOINED', NULL,                    'ALL_ROWS',          NULL),

 ('EST_THIRD_PARTY_MAPPING', 'TPRM', false, 'trpm_master',                   'DRIVER', NULL,                    'ALL_ROWS',          NULL),
 ('EST_THIRD_PARTY_MAPPING', 'TP',   true,  'archer_third_parties_g',        'JOINED', 'engagement_id',         'PER_KEY_LATEST',    'as_of_date'),
 ('EST_THIRD_PARTY_MAPPING', 'EMP',  true,  'archer_or_employee_mapping_g',  'JOINED', NULL,                    'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('EST_THIRD_PARTY_MAPPING', 'EST',  false, 'est_master',                    'JOINED', NULL,                    'ALL_ROWS',          NULL),

 ('RISK_UNIT_RISK_MAPPING',  'RU',   false, 'risk_unit_master',              'DRIVER', NULL,                    'ALL_ROWS',          NULL),
 ('RISK_UNIT_RISK_MAPPING',  'RUS',  true,  'archer_risk_unit_lvl3_g',       'JOINED', 'risk_unit_level_3_id',  'PER_KEY_LATEST',    'as_of_date'),
 ('RISK_UNIT_RISK_MAPPING',  'RTX',  true,  'archer_risk_taxonomy_g',        'JOINED', 'risk_taxonomy_id',      'PER_KEY_LATEST',    'as_of_date'),
 ('RISK_UNIT_RISK_MAPPING',  'RISK', false, 'risk_master',                   'JOINED', NULL,                    'ALL_ROWS',          NULL)
) AS v(job_code, alias, is_source, source_table, role, business_key_column, latest_mode, snapshot_column);

-- Joins: every condition uses LIST, so one value or a comma list both work.
-- A side may name several columns ("a, b"): their values form one list (Applications: SME + SVP ids).
INSERT INTO aur_transformation.transformation_join_config (updated_at, id, job_code, join_ordinal, left_alias, right_alias, join_type)
SELECT CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_join_config) + row_number() OVER (), v.*
FROM (VALUES
 ('EST_LE_MAPPING',          1, 'EST',   'EMP',  'INNER'),
 ('EST_LE_MAPPING',          2, 'EMP',   'LE',   'INNER'),
 ('EST_APPLICATION_MAPPING', 1, 'APP',   'AIW',  'INNER'),
 ('EST_APPLICATION_MAPPING', 2, 'AIW',   'EMP',  'INNER'),
 ('EST_APPLICATION_MAPPING', 3, 'EMP',   'EST',  'INNER'),
 ('EST_MODEL_MAPPING',       1, 'MODEL', 'RMG',  'INNER'),
 ('EST_MODEL_MAPPING',       2, 'RMG',   'EMP',  'INNER'),
 ('EST_MODEL_MAPPING',       3, 'EMP',   'EST',  'INNER'),
 ('EST_THIRD_PARTY_MAPPING', 1, 'TPRM',  'TP',   'INNER'),
 ('EST_THIRD_PARTY_MAPPING', 2, 'TP',    'EMP',  'INNER'),
 ('EST_THIRD_PARTY_MAPPING', 3, 'EMP',   'EST',  'INNER'),
 ('RISK_UNIT_RISK_MAPPING',  1, 'RU',    'RUS',  'INNER'),
 ('RISK_UNIT_RISK_MAPPING',  2, 'RUS',   'RTX',  'INNER'),
 ('RISK_UNIT_RISK_MAPPING',  3, 'RTX',   'RISK', 'INNER')
) AS v(job_code, join_ordinal, left_alias, right_alias, join_type);

-- left_format / right_format say what each side holds. Change one value when a source improves,
-- e.g. model_owners FIRST_LAST -> EMPLOYEE_ID once RMG has owner ids.
INSERT INTO aur_transformation.transformation_join_condition (updated_at, id, join_id, left_column, right_column, normalize, left_format, right_format)
SELECT CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_join_condition) + row_number() OVER (), j.id, v.left_column, v.right_column, 'LIST', v.left_format, v.right_format
FROM (VALUES
 ('EST_LE_MAPPING',          1, 'est_service_id',        'service_id',           'VALUE',       'VALUE'),
 ('EST_LE_MAPPING',          2, 'employee_le_code',      'le_code',              'VALUE',       'VALUE'),
 ('EST_APPLICATION_MAPPING', 1, 'app_code',              'application_code',     'VALUE',       'VALUE'),
 ('EST_APPLICATION_MAPPING', 2, 'business_sme_emp_id, business_authorizing_svp_emp_id', 'employee_id', 'EMPLOYEE_ID', 'EMPLOYEE_ID'),
 ('EST_APPLICATION_MAPPING', 3, 'service_id',            'est_service_id',       'VALUE',       'VALUE'),
 ('EST_MODEL_MAPPING',       1, 'model_id',              'model_id',             'VALUE',       'VALUE'),
 ('EST_MODEL_MAPPING',       2, 'model_owners',          'employee_name',        'FIRST_ONLY',  'FIRST_LAST'),  -- RMG has first names, Archer 'First Last'
 ('EST_MODEL_MAPPING',       3, 'service_id',            'est_service_id',       'VALUE',       'VALUE'),
 ('EST_THIRD_PARTY_MAPPING', 1, 'trpm_id',               'engagement_id',        'VALUE',       'VALUE'),
 ('EST_THIRD_PARTY_MAPPING', 2, 'engagement_manager_id', 'employee_id',          'EMPLOYEE_ID', 'EMPLOYEE_ID'),
 ('EST_THIRD_PARTY_MAPPING', 3, 'service_id',            'est_service_id',       'VALUE',       'VALUE'),
 ('RISK_UNIT_RISK_MAPPING',  1, 'risk_unit_code',        'risk_unit_level_3_id', 'VALUE',       'VALUE'),
 ('RISK_UNIT_RISK_MAPPING',  2, 'risk_instances',        'risk_instances',       'VALUE',       'VALUE'),
 ('RISK_UNIT_RISK_MAPPING',  3, 'risk_taxonomy_id',      'risk_code',            'VALUE',       'VALUE')
) AS v(job_code, join_ordinal, left_column, right_column, left_format, right_format)
JOIN aur_transformation.transformation_join_config j ON j.job_code = v.job_code AND j.join_ordinal = v.join_ordinal;

-- Filters: active masters and ESTs, active employees.
INSERT INTO aur_transformation.transformation_filter_config (case_insensitive, updated_at, id, job_code, source_alias, source_column, operator, filter_values)
SELECT true, CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_filter_config) + row_number() OVER (), v.*
FROM (VALUES
 ('EST_LE_MAPPING',          'EST',   'is_active',       'EQ', '{true}'::text[]),
 ('EST_LE_MAPPING',          'EMP',   'employee_status', 'EQ', '{A}'::text[]),
 ('EST_LE_MAPPING',          'LE',    'is_active',       'EQ', '{true}'::text[]),
 ('EST_APPLICATION_MAPPING', 'APP',   'is_active',       'EQ', '{true}'::text[]),
 ('EST_APPLICATION_MAPPING', 'EMP',   'employee_status', 'EQ', '{A}'::text[]),
 ('EST_APPLICATION_MAPPING', 'EST',   'is_active',       'EQ', '{true}'::text[]),
 ('EST_MODEL_MAPPING',       'MODEL', 'is_active',       'EQ', '{true}'::text[]),
 ('EST_MODEL_MAPPING',       'EMP',   'employee_status', 'EQ', '{A}'::text[]),
 ('EST_MODEL_MAPPING',       'EST',   'is_active',       'EQ', '{true}'::text[]),
 ('EST_THIRD_PARTY_MAPPING', 'TPRM',  'is_active',       'EQ', '{true}'::text[]),
 ('EST_THIRD_PARTY_MAPPING', 'EMP',   'employee_status', 'EQ', '{A}'::text[]),
 ('EST_THIRD_PARTY_MAPPING', 'EST',   'is_active',       'EQ', '{true}'::text[]),
 ('RISK_UNIT_RISK_MAPPING',  'RU',    'is_active',       'EQ', '{true}'::text[]),
 ('RISK_UNIT_RISK_MAPPING',  'RISK',  'is_active',       'EQ', '{true}'::text[])
) AS v(job_code, source_alias, source_column, operator, filter_values);
-- Application tier filter (MVP takes all tiers 0-4). Check the tier values first, then enable it if needed:
-- INSERT INTO aur_transformation.transformation_filter_config (job_code, source_alias, source_column, operator, filter_values)
-- VALUES ('EST_APPLICATION_MAPPING', 'APP', 'tier', 'IN', '{0,1,2,3,4}');

-- Columns: the pair (business key) plus evidence.
-- EVIDENCE counts distinct values of its source column. RUS.list__risk_instances is the shared risk
-- instance id the LIST join produced (LIST adds a "list__<column>" value column to the source).
INSERT INTO aur_transformation.transformation_column_config (updated_at, id, job_code, source_alias, source_column, target_column, transform, constant_value)
SELECT CURRENT_TIMESTAMP, (SELECT COALESCE(MAX(id), 0) FROM aur_transformation.transformation_column_config) + row_number() OVER (), v.*
FROM (VALUES
 ('EST_LE_MAPPING',          'EST',   'est_business_func_id', 'business_function_id', 'DIRECT', NULL),
 ('EST_LE_MAPPING',          'LE',    'le_code',              'le_code',              'DIRECT', NULL),
 ('EST_LE_MAPPING',          'EMP',   'employee_id',          'evidence',             'EVIDENCE',
   '{"ruleCode": "EST_LE_MAPPING", "relationshipPath": "EST -> Employee -> Legal Entity", "source": "archer_or_employee_mapping_g"}'),

 ('EST_APPLICATION_MAPPING', 'EST',   'est_business_func_id', 'business_function_id', 'DIRECT', NULL),
 ('EST_APPLICATION_MAPPING', 'APP',   'app_code',             'app_code',             'DIRECT', NULL),
 ('EST_APPLICATION_MAPPING', 'EMP',   'employee_id',          'evidence',             'EVIDENCE',
   '{"ruleCode": "EST_APPLICATION_OWNER_MAPPING", "relationshipPath": "EST -> Employee Role -> Application", "source": "snow_aiw_applications_g"}'),

 ('EST_MODEL_MAPPING',       'EST',   'est_business_func_id', 'business_function_id', 'DIRECT', NULL),
 ('EST_MODEL_MAPPING',       'MODEL', 'model_id',             'model_id',             'DIRECT', NULL),
 ('EST_MODEL_MAPPING',       'EMP',   'employee_id',          'evidence',             'EVIDENCE',
   '{"ruleCode": "EST_MODEL_OWNER_MAPPING", "relationshipPath": "EST -> Model Owner -> Model", "source": "rmg_model_inventory_g"}'),

 ('EST_THIRD_PARTY_MAPPING', 'EST',   'est_business_func_id', 'business_function_id', 'DIRECT', NULL),
 ('EST_THIRD_PARTY_MAPPING', 'TPRM',  'trpm_id',              'engagement_id',        'DIRECT', NULL),
 ('EST_THIRD_PARTY_MAPPING', 'EMP',   'employee_id',          'evidence',             'EVIDENCE',
   '{"ruleCode": "EST_THIRD_PARTY_MAPPING", "relationshipPath": "EST -> Engagement Manager -> Third Party", "source": "archer_third_parties_g"}'),

 ('RISK_UNIT_RISK_MAPPING',  'RU',    'risk_unit_code',       'risk_unit_code',       'DIRECT', NULL),
 ('RISK_UNIT_RISK_MAPPING',  'RISK',  'risk_code',            'risk_code',            'DIRECT', NULL),
 ('RISK_UNIT_RISK_MAPPING',  'RUS',   'list__risk_instances', 'evidence',             'EVIDENCE',
   '{"ruleCode": "RISK_UNIT_RISK_INSTANCE_MAPPING", "relationshipPath": "Risk Unit -> Risk Instance -> L3 Risk", "source": "ArcherX"}')
) AS v(job_code, source_alias, source_column, target_column, transform, constant_value);

-- Run order: each mapping after its masters.
INSERT INTO aur_transformation.transformation_dependency (job_code, depends_on_job_code)
SELECT v.job_code, v.depends_on
FROM (VALUES
 ('EST_LE_MAPPING',          'EST_MASTER_LOAD'),         ('EST_LE_MAPPING',          'LEGAL_ENTITY_MASTER_LOAD'),
 ('EST_APPLICATION_MAPPING', 'APPLICATION_MASTER_LOAD'), ('EST_APPLICATION_MAPPING', 'EST_MASTER_LOAD'),
 ('EST_MODEL_MAPPING',       'MODEL_MASTER_LOAD'),       ('EST_MODEL_MAPPING',       'EST_MASTER_LOAD'),
 ('EST_THIRD_PARTY_MAPPING', 'TRPM_MASTER_LOAD'),        ('EST_THIRD_PARTY_MAPPING', 'EST_MASTER_LOAD'),
 ('RISK_UNIT_RISK_MAPPING',  'RISK_UNIT_MASTER_LOAD'),   ('RISK_UNIT_RISK_MAPPING',  'RISK_MASTER_LOAD')
) AS v(job_code, depends_on)
WHERE EXISTS (SELECT 1 FROM aur_transformation.transformation_job_config j WHERE j.job_code = v.depends_on);

-- ---------- 5. Only where id has an identity/sequence: move it past the ids written above (no-op otherwise) ----------
SELECT setval(pg_get_serial_sequence('aur_transformation.transformation_source_config', 'id'), (SELECT COALESCE(MAX(id), 0) + 1 FROM aur_transformation.transformation_source_config), false);
SELECT setval(pg_get_serial_sequence('aur_transformation.transformation_join_config', 'id'), (SELECT COALESCE(MAX(id), 0) + 1 FROM aur_transformation.transformation_join_config), false);
SELECT setval(pg_get_serial_sequence('aur_transformation.transformation_join_condition', 'id'), (SELECT COALESCE(MAX(id), 0) + 1 FROM aur_transformation.transformation_join_condition), false);
SELECT setval(pg_get_serial_sequence('aur_transformation.transformation_filter_config', 'id'), (SELECT COALESCE(MAX(id), 0) + 1 FROM aur_transformation.transformation_filter_config), false);
SELECT setval(pg_get_serial_sequence('aur_transformation.transformation_column_config', 'id'), (SELECT COALESCE(MAX(id), 0) + 1 FROM aur_transformation.transformation_column_config), false);
