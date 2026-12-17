-- Runs inside each test's transaction and is rolled back with it.
DROP SCHEMA IF EXISTS aur_map_app CASCADE;
CREATE SCHEMA aur_map_app;

-- Owned by the main mAP API (only the columns this service reads).
CREATE TABLE aur_map_app.auditable_entity (ae_id varchar(64) PRIMARY KEY);
CREATE TABLE aur_map_app.auditable_entity_attributes (
    ae_id varchar(64), attr_type varchar(30), attr_id varchar(128), attr_status boolean);

-- Owned by the Transformation Service, as in the Legal_Entity tab of the workbook.
CREATE TABLE aur_map_app.legal_entity_master (le_code bigint PRIMARY KEY, le_name varchar(200), is_active boolean);
CREATE TABLE aur_map_app.est_legal_entity_mapping (
    id uuid PRIMARY KEY, est_id bigint NOT NULL, le_code bigint NOT NULL, evidence jsonb,
    active_flag boolean NOT NULL DEFAULT true, transformation_id varchar(36) NOT NULL, created_at timestamptz NOT NULL);
-- Models tab of the workbook.
CREATE TABLE aur_map_app.model_master (model_id varchar(255) PRIMARY KEY, model_name varchar(200), is_active boolean);
CREATE TABLE aur_map_app.est_model_mapping (
    id uuid PRIMARY KEY, business_function_id varchar(255) NOT NULL, model_id varchar(255) NOT NULL, evidence jsonb,
    active_flag boolean NOT NULL DEFAULT true, transformation_id varchar(36), created_at timestamptz NOT NULL DEFAULT now());
-- Application tab of the workbook.
CREATE TABLE aur_map_app.application_master (app_code varchar(100) PRIMARY KEY, app_name varchar(200), is_active boolean);
CREATE TABLE aur_map_app.est_application_mapping (
    id uuid PRIMARY KEY, business_function_id bigint NOT NULL, app_code varchar(100) NOT NULL, evidence jsonb,
    active_flag boolean NOT NULL DEFAULT true, transformation_id varchar(36), created_at timestamptz NOT NULL DEFAULT now());
-- mAP Generic Recommendation Service: the two tables it owns.
-- Safe to re-run. The mapping and master tables belong to the Transformation Service.

-- One row per recommendation rule: which mapping table links a driver attribute type to a target type.
-- The engine builds its SQL from these names, so only DBAs / a migration should write this table.
CREATE TABLE IF NOT EXISTS aur_map_app.recommendation_rule_config (
    rule_code                varchar(100) PRIMARY KEY,
    driver_attr_type         varchar(30)  NOT NULL,   -- EST, RISK_UNIT, ...
    target_attr_type         varchar(30)  NOT NULL,   -- LEGAL_ENTITY, APPLICATION, MODEL, THIRD_PARTY, RISK, ...
    mapping_source           varchar(128) NOT NULL,   -- schema.table of the mapping table
    driver_column            varchar(64)  NOT NULL,   -- driver id column in the mapping table
    target_column            varchar(64)  NOT NULL,   -- target id column in the mapping table
    evidence_column          varchar(64),             -- jsonb evidence column in the mapping table (null = none)
    mapping_active_column    varchar(64),             -- boolean "active" column in the mapping table (null = all rows active)
    master_source            varchar(128) NOT NULL,   -- schema.table of the target master
    master_id_column         varchar(64)  NOT NULL,   -- stable target id in the master
    master_name_column       varchar(64)  NOT NULL,   -- target display name
    master_active_column     varchar(64),             -- boolean "active" column in the master (null = all rows active)
    relationship_path        varchar(300) NOT NULL,   -- shown to the user, e.g. EST -> Employee Role -> Application
    reason_template          text         NOT NULL,   -- GENERIC reason, used when the evidence can't fill the detailed one
    detailed_reason_template text,                    -- DETAILED reason with {evidenceKey} placeholders (null = always generic)
    enabled                  boolean      NOT NULL DEFAULT true,
    CONSTRAINT uq_recommendation_rule UNIQUE (driver_attr_type, target_attr_type, mapping_source)
);

-- Current recommendations per AE. One row per AE + target type + target id.
-- TODO: this is the shape the service expects; line it up with the existing table before deploying.
CREATE TABLE IF NOT EXISTS aur_map_app.ae_attribute_recommendation (
    id                uuid         PRIMARY KEY,
    ae_id             varchar(64)  NOT NULL,
    ae_internal_id    varchar(64),
    attr_type         varchar(30)  NOT NULL,          -- target type, e.g. APPLICATION
    attr_id           varchar(128) NOT NULL,
    attr_name         varchar(500) NOT NULL,
    status            varchar(20)  NOT NULL,          -- PENDING, ACCEPTED, REJECTED, SUPERSEDED
    rule_code         varchar(100) NOT NULL,
    relationship_path varchar(300),
    reason_type       varchar(20)  NOT NULL,          -- DETAILED or GENERIC
    reason_text       text         NOT NULL,
    evidence          jsonb,
    created_on        timestamptz  NOT NULL,
    created_by        varchar(100) NOT NULL,
    modified_on       timestamptz  NOT NULL,
    modified_by       varchar(100) NOT NULL,
    CONSTRAINT uq_ae_attr_recommendation UNIQUE (ae_id, attr_type, attr_id),
    CONSTRAINT ck_ae_attr_recommendation_status
        CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'SUPERSEDED')),
    CONSTRAINT ck_ae_attr_recommendation_reason_type CHECK (reason_type IN ('DETAILED', 'GENERIC'))
);
CREATE INDEX IF NOT EXISTS ix_ae_attr_recommendation_ae ON aur_map_app.ae_attribute_recommendation (ae_id, status);
-- The five rules from mAP_Attribute_Master_and_Recommendation_Reference_v2.
-- Legal Entity, Application, Model and Third Party follow the workbook (mapping table spec, reasons and evidence JSON).
-- The Application, Model and Third Party mappings key on business_function_id, the L4 EST Business Function ID, which is the EST id.
-- TODO: Risk is a placeholder until their mapping specs are shared:
-- table and column names, reason texts and the evidence keys in their detailed templates.
--
-- Placeholders in detailed_reason_template: any top-level key of the evidence JSON ({employeeCount}),
-- plus {targetName}, {targetType}, {driverType}, {driverIds}. The detailed text is used only when the
-- mapping row has evidence and every placeholder has a value; otherwise reason_template (generic) is.

INSERT INTO aur_map_app.recommendation_rule_config (
    rule_code, driver_attr_type, target_attr_type,
    mapping_source, driver_column, target_column, evidence_column, mapping_active_column,
    master_source, master_id_column, master_name_column, master_active_column,
    relationship_path, reason_template, detailed_reason_template, enabled)
VALUES
('EST_LE_EMPLOYEE_MAPPING', 'EST', 'LEGAL_ENTITY',
 'aur_map_app.est_legal_entity_mapping', 'est_id', 'le_code', 'evidence', 'active_flag',
 'aur_map_app.legal_entity_master', 'le_code', 'le_name', 'is_active',            -- TODO: check le_name
 'EST -> Employee -> Legal Entity',
 'This Legal Entity is recommended because it is associated with an EST currently tagged to this Auditable Entity.',
 'This Legal Entity is recommended because {employeeCount} active employees belonging to an EST business function associated with this Auditable Entity are registered under this Legal Entity.',
 true),
('EST_APPLICATION_OWNER_MAPPING', 'EST', 'APPLICATION',
 'aur_map_app.est_application_mapping', 'business_function_id', 'app_code', 'evidence', 'active_flag',
 'aur_map_app.application_master', 'app_code', 'app_name', 'is_active',            -- TODO: check app_name
 'EST -> Employee Role -> Application',
 'This Application is recommended because it is associated with an EST currently tagged to this Auditable Entity.',
 'This Application is recommended because its Business SME and/or Authorizing SVP belongs to an EST Business Function associated with this Auditable Entity.',
 true),
('EST_MODEL_OWNER_MAPPING', 'EST', 'MODEL',
 'aur_map_app.est_model_mapping', 'business_function_id', 'model_id', 'evidence', 'active_flag',
 'aur_map_app.model_master', 'model_id', 'model_name', 'is_active',                -- TODO: check model_name
 'EST -> Employee -> Model',
 'This Model is recommended because it is associated with an EST currently tagged to this Auditable Entity.',
 'This Model is recommended because {ownerCount} of its registered Model Owners belong to an Enterprise Service Taxonomy (EST) business function associated with this Auditable Entity.',
 true),
('EST_TPRM_ENGAGEMENT_MANAGER', 'EST', 'THIRD_PARTY',
 'aur_map_app.est_third_party_mapping', 'business_function_id', 'engagement_id', 'evidence', 'active_flag',
 'aur_map_app.third_party_master', 'engagement_id', 'third_party_name', 'is_active', -- TODO: check master and name column
 'EST -> Employee -> Engagement Manager -> Third Party',
 'This Third Party is recommended because it is associated with an EST currently tagged to this Auditable Entity.',
 'This Third Party is recommended because its Engagement Manager belongs to an EST business function associated with this Auditable Entity.',
 true),
('RISK_UNIT_RISK_MAPPING', 'RISK_UNIT', 'RISK',
 'aur_map_app.risk_unit_risk_mapping', 'risk_unit_id', 'risk_id', 'evidence', 'active_flag',
 'aur_map_app.risk_master', 'risk_id', 'risk_name', 'is_active',
 'Risk Unit -> Risk Instance -> Risk',
 'This Risk is recommended because it is associated with a Risk Unit currently tagged to this Auditable Entity.',
 'This Risk is recommended because {riskInstanceCount} risk instances of a Risk Unit associated with this Auditable Entity point to it.',
 true)
ON CONFLICT (rule_code) DO NOTHING;

INSERT INTO aur_map_app.auditable_entity VALUES ('AE1001');
INSERT INTO aur_map_app.auditable_entity_attributes VALUES
    ('AE1001', 'est', '10001', true),
    ('AE1001', 'est', '10002', true),
    ('AE1001', 'legalEntity', '2004', true),   -- already tagged: never recommended
    ('AE1001', 'est', '10009', false);         -- removed tag: not a driver

INSERT INTO aur_map_app.legal_entity_master VALUES
    (2001, 'Legal Entity A', true), (2002, 'Legal Entity B', true), (2003, 'Closed Entity', false),
    (2004, 'Tagged Entity', true), (2005, 'No Evidence Entity', true), (2009, 'Other Entity', true);

INSERT INTO aur_map_app.est_legal_entity_mapping VALUES
    (gen_random_uuid(), 10001, 2001, '{"ruleCode":"EST_LE_EMPLOYEE_MAPPING","estId":"10001","legalEntityCode":"2001","employeeCount":2,"employees":[{"employeeId":"EMP101"},{"employeeId":"EMP102"}],"source":"archer_or_employee_mapping_g"}', true, 'T1', now()),
    (gen_random_uuid(), 10002, 2001, '{"ruleCode":"EST_LE_EMPLOYEE_MAPPING","estId":"10002","legalEntityCode":"2001","employeeCount":3,"employees":[{"employeeId":"EMP201"}],"source":"archer_or_employee_mapping_g"}', true, 'T1', now()),
    (gen_random_uuid(), 10001, 2002, '{"estId":"10001","legalEntityCode":"2002","employeeCount":1}', true, 'T1', now()),
    (gen_random_uuid(), 10001, 2003, '{"employeeCount":4}', true, 'T1', now()),           -- inactive master
    (gen_random_uuid(), 10001, 2004, '{"employeeCount":4}', true, 'T1', now()),           -- already tagged
    (gen_random_uuid(), 10002, 2005, null, true, 'T1', now()),                           -- no evidence
    (gen_random_uuid(), 10001, 2009, '{"employeeCount":9}', false, 'T1', now()),          -- inactive mapping
    (gen_random_uuid(), 10009, 2009, '{"employeeCount":9}', true, 'T1', now());           -- EST not on the AE

INSERT INTO aur_map_app.application_master VALUES ('APP123', 'Custody Processing Application', true);
INSERT INTO aur_map_app.est_application_mapping (id, business_function_id, app_code, evidence) VALUES
    (gen_random_uuid(), 10001, 'APP123', '{"ruleCode":"EST_APPLICATION_OWNER_MAPPING","estId":"10001","applicationCode":"APP123","relationshipCount":2,"relationships":[{"role":"BUSINESS_SME","employeeId":"EMP101","businessFunctionId":"10001"},{"role":"AUTHORIZING_SVP","employeeId":"EMP102","businessFunctionId":"10001"}],"source":"snow_aiw_applications_g_excel"}');

INSERT INTO aur_map_app.model_master VALUES ('MOD123', 'Collateral Valuation Model', true);
INSERT INTO aur_map_app.est_model_mapping (id, business_function_id, model_id, evidence) VALUES
    (gen_random_uuid(), '10001', 'MOD123', '{"ruleCode":"EST_MODEL_OWNER_MAPPING","estId":"10001","modelId":"MOD123","ownerCount":2,"owners":[{"employeeId":"EMP101"},{"employeeId":"EMP102"}],"source":"rmg_model_inventory_g"}');

-- Only the Legal Entity, Application and Model tables exist in this test database.
UPDATE aur_map_app.recommendation_rule_config SET enabled = false
WHERE rule_code NOT IN ('EST_LE_EMPLOYEE_MAPPING', 'EST_APPLICATION_OWNER_MAPPING', 'EST_MODEL_OWNER_MAPPING');
