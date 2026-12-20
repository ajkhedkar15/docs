-- Three jobs copied from the live config (EST master, Legal Entity master, EST-LE mapping) plus small source tables.

-- ---------- source tables (stand-ins for the Databricks-synced tables) ----------
CREATE TABLE audit_foundational_v1.archer_legal_entities_g (
    oracle_internal_number text, legal_entity_name text, compliance_program_coverage_model text,
    child_legal_entities text, company_status text, registered_country text, as_of_date date);
CREATE TABLE aur_shared_foundational.msi_ref_legal_entity_details_g (
    legal_entity_code text, key text, enhanced_governance_entity_flag text, material_entity text, as_of_date date);
CREATE TABLE audit_foundational_v1.archer_or_employee_mapping_g (
    employee_id text, employee_status text, service_id text, employee_le_code text, as_of_date date);
CREATE TABLE audit_foundational_v1.est_business_owners_g (
    level_4_business_function_id text, level_4_business_function_name text, level_4_business_function_description text,
    service_id int8, level_1_service_name text, level_2_service_name text, level_3_service_name text, as_of_date date);
CREATE TABLE aur_shared_foundational.msi_ref_est_details_g (
    business_function_id int4, key text, rrp_service_id text, critical_service_flag text, as_of_date date);

INSERT INTO audit_foundational_v1.archer_legal_entities_g VALUES
 ('00123', ' State Street Bank ', 'Tier 1', '00456 - SSGA Ltd; 00789 - Closed Co; 00123 - Self', 'Active', 'US', '2026-12-06'),   -- older snapshot: ignored
 ('00123', ' State Street Bank ', 'Tier 1', '00456 - SSGA Ltd; 00789 - Closed Co; 00123 - Self', 'Active', 'US', '2026-12-07'),
 ('00456', 'SSGA Ltd',            '',       '',     'ACTIVE', 'GB', '2026-12-07'),
 ('00789', 'Closed Co',           'Tier 3', '',     'Inactive','IE', '2026-12-07'),  -- filtered out
 ('  ',    'No Code Ltd',         'Tier 2', '',     'Active', 'LU', '2026-12-07');   -- blank key: rejected
INSERT INTO aur_shared_foundational.msi_ref_legal_entity_details_g VALUES
 ('00123', 'MSI-LE-1', 'Y', 'Y', '2026-12-07');

INSERT INTO audit_foundational_v1.archer_or_employee_mapping_g VALUES
 ('E1', 'A', '501', '00123', '2026-12-07'),
 ('E2', 'A', '501', '00456', '2026-12-07'),
 ('E3', 'T', '502', '00123', '2026-12-07');   -- terminated: filtered out
INSERT INTO audit_foundational_v1.est_business_owners_g VALUES
 ('9001', 'Custody EST', 'Custody services', 501, 'L1 Custody', 'L2 Custody', 'L3 Custody', '2026-12-07'),
 ('9002', 'FX EST',      'FX services',      502, 'L1 FX',      'L2 FX',      'L3 FX',      '2026-12-07');
INSERT INTO aur_shared_foundational.msi_ref_est_details_g VALUES
 (9001, 'MSI-EST-1', 'RRP-1', 'Yes', '2026-12-07');

-- ---------- jobs ----------
INSERT INTO aur_transformation.transformation_job_config
 (job_code, module_code, entity_type, job_type, target_schema, target_table, business_key_column, load_mode, enabled)
VALUES
 ('EST_MASTER_LOAD',          'ATTRIBUTE_TAGGING', 'EST',          'MASTER',  'aur_map_test', 'est_master',               '{est_business_func_id}',           'FULL_RELOAD', true),
 ('LEGAL_ENTITY_MASTER_LOAD', 'ATTRIBUTE_TAGGING', 'LEGAL_ENTITY', 'MASTER',  'aur_map_test', 'legal_entity_master',      '{le_code}',                        'FULL_RELOAD', true),
 ('EST_LE_MAPPING',           'ATTRIBUTE_TAGGING', 'EST_LE',       'MAPPING', 'aur_map_test', 'est_legal_entity_mapping', '{business_function_id,le_code}',   'SYNC',        true);

INSERT INTO aur_transformation.transformation_source_config
 (job_code, alias, source_schema, source_table, role, business_key_column, latest_mode, snapshot_column) VALUES
 ('EST_MASTER_LOAD', 'EMP_MAP',   'audit_foundational_v1',   'archer_or_employee_mapping_g', 'DRIVER', NULL,                           'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('EST_MASTER_LOAD', 'EST_OWNER', 'audit_foundational_v1',   'est_business_owners_g',        'JOINED', 'level_4_business_function_id', 'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('EST_MASTER_LOAD', 'MSI_EST',   'aur_shared_foundational', 'msi_ref_est_details_g',        'JOINED', 'business_function_id',         'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'LE',     'audit_foundational_v1',   'archer_legal_entities_g',         'DRIVER', 'oracle_internal_number', 'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'MSI_LE', 'aur_shared_foundational', 'msi_ref_legal_entity_details_g', 'JOINED', 'legal_entity_code',      'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('EST_LE_MAPPING', 'EST', 'aur_map_test',          'est_master',                   'DRIVER', NULL, 'ALL_ROWS',          NULL),
 ('EST_LE_MAPPING', 'EMP', 'audit_foundational_v1', 'archer_or_employee_mapping_g', 'JOINED', NULL, 'COMPLETE_SNAPSHOT', 'as_of_date'),
 ('EST_LE_MAPPING', 'LE',  'aur_map_test',          'legal_entity_master',          'JOINED', NULL, 'ALL_ROWS',          NULL);

INSERT INTO aur_transformation.transformation_column_config (job_code, source_alias, source_column, target_column, transform) VALUES
 ('EST_MASTER_LOAD', 'EST_OWNER', 'level_4_business_function_id',          'est_business_func_id',     'DIRECT'),
 ('EST_MASTER_LOAD', 'EST_OWNER', 'level_4_business_function_name',        'est_name',                 'TRIM'),
 ('EST_MASTER_LOAD', 'EST_OWNER', 'level_4_business_function_description', 'est_desc',                 'TRIM'),
 ('EST_MASTER_LOAD', 'EST_OWNER', 'service_id',                            'est_service_id',           'DIRECT'),
 ('EST_MASTER_LOAD', 'MSI_EST',   'key',                                   'est_key',                  'NULLIF_EMPTY'),
 ('EST_MASTER_LOAD', 'MSI_EST',   'rrp_service_id',                        'rrp_service_id',           'NULLIF_EMPTY'),
 ('EST_MASTER_LOAD', 'MSI_EST',   'critical_service_flag',                 'critical_service_flag',    'NULLIF_EMPTY'),
 ('EST_MASTER_LOAD', 'EST_OWNER', 'level_1_service_name',                  'est_level_1_service_name', 'NULLIF_EMPTY'),
 ('EST_MASTER_LOAD', 'EST_OWNER', 'level_2_service_name',                  'est_level_2_service_name', 'NULLIF_EMPTY'),
 ('EST_MASTER_LOAD', 'EST_OWNER', 'level_3_service_name',                  'est_level_3_service_name', 'NULLIF_EMPTY'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'LE',     'oracle_internal_number',            'le_code',                         'TRIM'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'LE',     'legal_entity_name',                 'le_name',                         'TRIM'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'LE',     'compliance_program_coverage_model', 'le_tier',                         'NULLIF_EMPTY'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'LE',     'child_legal_entities',              'le_has_child',                    'NOT_BLANK'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'LE',     'company_status',                    'le_status',                       'TRIM'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'MSI_LE', 'key',                               'le_key',                          'NULLIF_EMPTY'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'LE',     'registered_country',                'registered_country',              'NULLIF_EMPTY'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'MSI_LE', 'enhanced_governance_entity_flag',   'enhanced_governance_entity_flag', 'NULLIF_EMPTY'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'MSI_LE', 'material_entity',                   'material_entity',                 'NULLIF_EMPTY'),
 ('EST_LE_MAPPING', 'EST', 'est_business_func_id', 'business_function_id', 'DIRECT'),
 ('EST_LE_MAPPING', 'LE',  'le_code',              'le_code',              'DIRECT');

INSERT INTO aur_transformation.transformation_filter_config (job_code, source_alias, source_column, operator, filter_values) VALUES
 ('EST_MASTER_LOAD',          'EMP_MAP', 'employee_status', 'EQ', '{A}'),
 ('LEGAL_ENTITY_MASTER_LOAD', 'LE',      'company_status',  'EQ', '{ACTIVE}'),
 ('EST_LE_MAPPING',           'EMP',     'employee_status', 'EQ', '{A}'),
 ('EST_LE_MAPPING',           'EST',     'is_active',       'EQ', '{true}');

INSERT INTO aur_transformation.transformation_join_config (id, job_code, join_ordinal, left_alias, right_alias, join_type) VALUES
 (1, 'EST_MASTER_LOAD',          1, 'EMP_MAP',   'EST_OWNER', 'INNER'),
 (2, 'EST_MASTER_LOAD',          2, 'EST_OWNER', 'MSI_EST',   'LEFT'),
 (3, 'LEGAL_ENTITY_MASTER_LOAD', 1, 'LE',        'MSI_LE',    'LEFT'),
 (42, 'EST_LE_MAPPING',          1, 'EST',       'EMP',       'INNER'),
 (43, 'EST_LE_MAPPING',          2, 'EMP',       'LE',        'INNER');

INSERT INTO aur_transformation.transformation_join_condition (join_id, left_column, right_column, normalize) VALUES
 (1,  'service_id',                   'service_id',           'TEXT'),
 (2,  'level_4_business_function_id', 'business_function_id', 'TEXT'),
 (3,  'oracle_internal_number',       'legal_entity_code',    'TRIM'),
 (42, 'est_service_id',               'service_id',           'NONE'),
 (43, 'employee_le_code',             'le_code',              'TRIM');

INSERT INTO aur_transformation.transformation_dependency (job_code, depends_on_job_code) VALUES
 ('EST_LE_MAPPING', 'EST_MASTER_LOAD'),
 ('EST_LE_MAPPING', 'LEGAL_ENTITY_MASTER_LOAD');

-- ---------- LE parent/child (11_handler_tables_from_config.sql moves it to its own job) ----------
UPDATE aur_transformation.transformation_job_config SET handler_key = 'le_parent_child'
WHERE job_code = 'LEGAL_ENTITY_MASTER_LOAD';
