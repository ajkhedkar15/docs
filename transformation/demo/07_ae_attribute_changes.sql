-- AE_ATTRIBUTE_LOAD with the new AeAttributeHandler (handler_key ae_attribute). Run these on your DB.
-- Config tables live in aur_transformation (Tables.SCHEMA in the code). Change it in both places if yours differs.

-- 1. New load_mode HANDLER: the engine reads and checks the source, the handler writes the target.
ALTER TABLE aur_transformation.transformation_job_config
    DROP CONSTRAINT IF EXISTS transformation_job_config_load_mode_check;
ALTER TABLE aur_transformation.transformation_job_config
    ADD CONSTRAINT transformation_job_config_load_mode_check
        CHECK (load_mode IN ('SYNC', 'UPSERT', 'FULL_RELOAD', 'HANDLER'));

-- 2. Raw M7 attr_type -> mAP attr_type (replaces AttributeTypeMappingEnum). Matched trimmed and case-insensitive.
--    A type that is not listed is kept as it is (trimmed). Add a row here instead of changing code.
CREATE TABLE IF NOT EXISTS aur_transformation.ae_attribute_type_mapping (
    source_attr_type  text  NOT NULL,   -- as M7 sends it, e.g. Direct Legal Entity
    attr_type         text  NOT NULL,   -- as mAP stores it, e.g. Legal Entity
    CONSTRAINT ae_attribute_type_mapping_pkey PRIMARY KEY (source_attr_type)
);
INSERT INTO aur_transformation.ae_attribute_type_mapping (source_attr_type, attr_type) VALUES
 ('EST Feed',              'EST / Business Function'),
 ('Assets',                'Applications'),
 ('Standards',             'Regulations'),
 ('Flod Risk Units',       'Risk Units'),
 ('Flod Risk Unit',        'Risk Units'),
 ('Location Direct',       'Location'),
 ('Direct Legal Entity',   'Legal Entity'),
 ('Relevant Legal Entity', 'Legal Entity'),
 ('Legal Entity',          'Legal Entity'),
 ('Risks',                 'Risks'),
 ('Models',                'Models'),
 ('Third Parties',         'Third Parties'),
 ('Products',              'Products'),
 ('Standards Transform',   'Standards')
ON CONFLICT (source_attr_type) DO NOTHING;

-- 3. How each mAP attr_type is matched to its master (your aur_map_app table, moved next to the other config).
--    method:       DIRECT / INDIRECT = trimmed value equals master_column; NAME = same, ignoring case.
--    source_field: a target_column of AE_ATTRIBUTE_LOAD's column config (source_attr_id, attr_name, custom_column_1...).
--    master_table: must be the target of exactly one MASTER job; its business key becomes ref_code.
CREATE TABLE IF NOT EXISTS aur_transformation.ae_attribute_resolution_config (
    id            int4          NOT NULL,
    attr_type     text          NOT NULL,
    "method"      varchar(20)   NOT NULL,
    source_field  varchar(63)   NOT NULL,
    master_table  varchar(63)   NOT NULL,
    master_column varchar(63)   NOT NULL,
    enabled       bool          NOT NULL DEFAULT true,
    description   varchar(1000) NULL,
    CONSTRAINT ae_attribute_resolution_config_pkey PRIMARY KEY (id),
    CONSTRAINT uq_ae_attribute_resolution_attr_type UNIQUE (attr_type),
    CONSTRAINT ae_attribute_resolution_config_method_check CHECK ("method" IN ('DIRECT', 'INDIRECT', 'NAME'))
);
INSERT INTO aur_transformation.ae_attribute_resolution_config
 (id, attr_type, "method", source_field, master_table, master_column) VALUES
 (1,  'EST / Business Function', 'DIRECT',   'source_attr_id',  'est_master',          'est_business_func_id'),
 (2,  'Legal Entity',            'DIRECT',   'source_attr_id',  'legal_entity_master', 'le_code'),
 (3,  'Models',                  'DIRECT',   'source_attr_id',  'model_master',        'model_id'),
 (4,  'Risk Units',              'DIRECT',   'source_attr_id',  'risk_unit_master',    'risk_unit_code'),
 (5,  'Risks',                   'NAME',     'attr_name',       'risk_master',         'risk_level_3'),
 (6,  'Third Parties',           'DIRECT',   'source_attr_id',  'trpm_master',         'trpm_id'),
 (7,  'Regulations',             'NAME',     'attr_name',       'regulation_master',   'reg_name'),
 (8,  'Applications',            'INDIRECT', 'custom_column_1', 'application_master',  'app_code'),
 (9,  'Products',                'DIRECT',   'source_attr_id',  'product_master',      'product_id'),
 (10, 'Location',                'DIRECT',   'source_attr_id',  'location_master',     'locationId')
ON CONFLICT (id) DO NOTHING;

-- 4. The job: the handler writes the target. Business key = the tag's natural key (blank parts are reported
--    as rejected rows, repeated keys as duplicates). Max 20% of current M7 tags may be removed in one run.
UPDATE aur_transformation.transformation_job_config
   SET load_mode = 'HANDLER',
       handler_key = 'ae_attribute',
       business_key_column = '{ae_id,ae_internal_id,attr_type,source_attr_id}',
       max_drop_percent = 20,
       inactive_status_column = 'attr_status',
       inactive_status_value = 'Inactive'
 WHERE job_code = 'AE_ATTRIBUTE_LOAD';

-- 5. Columns the handler also needs: label_names and custom_column_1..5 (for metadata and INDIRECT matching).
INSERT INTO aur_transformation.transformation_column_config (job_code, source_alias, source_column, target_column, transform)
SELECT 'AE_ATTRIBUTE_LOAD', 'AE_ATTR', c, c, 'NULLIF_EMPTY'
FROM unnest(ARRAY['label_names', 'custom_column_1', 'custom_column_2', 'custom_column_3', 'custom_column_4',
                  'custom_column_5']) AS c
WHERE NOT EXISTS (SELECT 1 FROM aur_transformation.transformation_column_config
                  WHERE job_code = 'AE_ATTRIBUTE_LOAD' AND target_column = c);

-- 6. Then remove AE_ATTRIBUTE_LOAD from transformation.v2.excluded-jobs in application.yml.
