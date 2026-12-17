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
