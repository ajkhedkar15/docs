-- Demo only: the AE source and target as they are in your DB today, plus your current AE config.
-- Run after 01-03. Then run 05_auditable_entity_changes.sql (the changes you also run on your DB).

CREATE TABLE IF NOT EXISTS audit_foundational_v1.msi_auditable_entity_details_g (
    ae_id text, ae_name text, ae_description text, ae_status text, ae_internal_object_id text,
    ae_owner_name text, business_area text, division text, is_current text, ae_modified_on timestamp);

CREATE TABLE IF NOT EXISTS aur_map_test.auditable_entity (
    id                    uuid         NOT NULL,
    ae_id                 text         NOT NULL,
    ae_name               text         NOT NULL,
    ae_desc               text         NOT NULL,
    ae_status             text         NOT NULL,
    ae_internal_id        text         NOT NULL,
    ae_owner              _varchar     NULL,
    business_area         text         NULL,
    division              text         NULL,
    modified_on           timestamptz(6) NULL,
    modified_by           text         NULL,
    recommendation_count  int4         NULL,
    "comments"            text         NULL,
    "version"             int8         NOT NULL DEFAULT 0,
    CONSTRAINT pk_auditable_entity PRIMARY KEY (id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_auditable_entity_ae_identity ON aur_map_test.auditable_entity (ae_id, ae_internal_id);

INSERT INTO audit_foundational_v1.msi_auditable_entity_details_g VALUES
 ('AE1', 'Payments',  '',               'ACTIVE',   'IO1', 'Alice Smith, Bob Lee', 'Ops', 'NA', 'Y', '2026-12-01'), -- blank desc: falls back to name
 ('AE2', 'Old name',  'Custody',        'ACTIVE',   'IO2', 'Carol',                'Ops', 'EU', 'Y', '2026-11-01'), -- older row of IO2: ignored
 ('AE2', 'Custody',   'Custody ops',    'ACTIVE',   'IO2', 'Carol',                'Ops', 'EU', 'Y', '2026-12-01'),
 ('AE3', 'Not current','x',             'ACTIVE',   'IO3', 'Dan',                  'Ops', 'NA', 'N', '2026-12-01'), -- is_current = N: filtered
 ('AE4', 'Closed',    'x',              'INACTIVE', 'IO4', 'Eve',                  'Ops', 'NA', 'Y', '2026-12-01'), -- inactive: filtered
 ('AE5', 'No id',     'x',              'ACTIVE',   '',    'Fay',                  'Ops', 'NA', 'Y', '2026-12-01'); -- blank internal id: rejected

-- An AE that MAP already has but is no longer active in the source: the run must set it inactive.
INSERT INTO aur_map_test.auditable_entity (id, ae_id, ae_name, ae_desc, ae_status, ae_internal_id, recommendation_count, "version")
VALUES (gen_random_uuid(), 'AE9', 'Retired', 'Retired', 'ACTIVE', 'IO9', 3, 2);

-- Your current AE config (from the screenshots).
INSERT INTO aur_transformation.transformation_job_config
 (job_code, module_code, entity_type, job_type, target_schema, target_table, business_key_column, load_mode, enabled)
VALUES ('AE_MASTER_LOAD', 'ATTRIBUTE_TAGGING', 'AUDITABLE_ENTITY', 'MASTER', 'aur_map_test', 'auditable_entity',
        '{ae_internal_id}', 'SYNC', true)
ON CONFLICT (job_code) DO NOTHING;

INSERT INTO aur_transformation.transformation_source_config
 (job_code, alias, source_schema, source_table, role, business_key_column, latest_mode, snapshot_column) VALUES
 ('AE_MASTER_LOAD', 'AE', 'audit_foundational_v1', 'msi_auditable_entity_details_g', 'DRIVER',
  'ae_internal_object_id', 'PER_KEY_LATEST', 'ae_modified_on');

INSERT INTO aur_transformation.transformation_filter_config
 (job_code, source_alias, source_column, operator, filter_values, case_insensitive) VALUES
 ('AE_MASTER_LOAD', 'AE', 'ae_status',  'EQ', '{ACTIVE}', true),
 ('AE_MASTER_LOAD', 'AE', 'is_current', 'EQ', '{Y}',      true);

INSERT INTO aur_transformation.transformation_column_config (job_code, source_alias, source_column, target_column, transform) VALUES
 ('AE_MASTER_LOAD', 'AE', 'ae_id',                 'ae_id',          'TRIM'),
 ('AE_MASTER_LOAD', 'AE', 'ae_name',               'ae_name',        'TRIM'),
 ('AE_MASTER_LOAD', 'AE', 'ae_description',        'ae_desc',        'NULLIF_EMPTY'),
 ('AE_MASTER_LOAD', 'AE', 'ae_status',             'ae_status',      'TRIM'),
 ('AE_MASTER_LOAD', 'AE', 'ae_internal_object_id', 'ae_internal_id', 'TRIM'),
 ('AE_MASTER_LOAD', 'AE', 'business_area',         'business_area',  'NULLIF_EMPTY'),
 ('AE_MASTER_LOAD', 'AE', 'division',              'division',       'NULLIF_EMPTY');
