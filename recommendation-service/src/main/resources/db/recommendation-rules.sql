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
