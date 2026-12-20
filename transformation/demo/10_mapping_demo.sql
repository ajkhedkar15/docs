-- Local only: small source and master tables so the 4 new mapping jobs of 09_mapping_changes.sql can run.
-- Run BEFORE 09. On the real database these tables already exist.
CREATE SCHEMA IF NOT EXISTS audit_foundational;

-- Employees (names as 'Last, First'): latest snapshot 2026-12-07. 103 is terminated, 104 has no EST, the 12-01 row is old.
CREATE TABLE IF NOT EXISTS audit_foundational.archer_or_employee_mapping_g (
    employee_id varchar, employee_name varchar(50), employee_status varchar(50), service_id int4,
    employee_le_code int4, as_of_date varchar(50));
TRUNCATE audit_foundational.archer_or_employee_mapping_g;
INSERT INTO audit_foundational.archer_or_employee_mapping_g VALUES
 ('101', 'Smith, John A.', 'A', 501, 1704, '2026-12-07'),
 ('102', 'Doe, Jane',      'A', 501, 1704, '2026-12-07'),
 ('103', 'Stone, Bob',     'T', 501, 1704, '2026-12-07'),
 ('104', 'Lee, Ann',       'A', 999, 1704, '2026-12-07'),
 ('105', 'Old Row',       'A', 501, 1704, '2026-12-01');

-- Applications: MCF latest row has SME 101 + SVP 102 (older row ignored); APP2 only has a terminated SME;
-- OLD is inactive in the master.
ALTER TABLE aur_map_test.application_master ADD COLUMN IF NOT EXISTS tier varchar;
INSERT INTO aur_map_test.application_master (app_code, is_active, tier)
SELECT v.app_code, v.is_active, v.tier FROM (VALUES ('APP2', true, '1')) v(app_code, is_active, tier)
WHERE NOT EXISTS (SELECT 1 FROM aur_map_test.application_master m WHERE m.app_code = v.app_code);
CREATE TABLE IF NOT EXISTS audit_foundational.snow_aiw_applications_g (
    application_code varchar(50), business_sme_emp_id int4, business_authorizing_svp_emp_id int4, as_of_date varchar(50));
TRUNCATE audit_foundational.snow_aiw_applications_g;
INSERT INTO audit_foundational.snow_aiw_applications_g VALUES
 ('MCF',  104, NULL, '2026-12-01'),
 ('MCF',  101, 102,  '2026-12-07'),
 ('APP2', 103, NULL, '2026-12-07'),
 ('OLD',  101, NULL, '2026-12-07');

-- Models: M1 owners are names ("First [Middle] Last, ..."); M2's owner is terminated.
CREATE TABLE IF NOT EXISTS aur_map_test.model_master (model_id varchar PRIMARY KEY, is_active bool NOT NULL DEFAULT true);
INSERT INTO aur_map_test.model_master VALUES ('M1', true), ('M2', true) ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS audit_foundational.rmg_model_inventory_g (model_id varchar(50), model_owners text, as_of_date varchar(50));
TRUNCATE audit_foundational.rmg_model_inventory_g;
INSERT INTO audit_foundational.rmg_model_inventory_g VALUES
 ('M1', 'Ann Lee',                 '2026-12-01'),
 ('M1', 'John Smith, jane doe',    '2026-12-07'),
 ('M2', 'Bob Stone',               '2026-12-07');

-- Third parties: ENG1 has two managers on the latest date (both count), the 12-01 row is old.
CREATE TABLE IF NOT EXISTS aur_map_test.trpm_master (trpm_id varchar PRIMARY KEY, is_active bool NOT NULL DEFAULT true);
INSERT INTO aur_map_test.trpm_master VALUES ('ENG1', true) ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS audit_foundational.archer_third_parties_g (engagement_id text, engagement_manager_id text, as_of_date text);
TRUNCATE audit_foundational.archer_third_parties_g;
INSERT INTO audit_foundational.archer_third_parties_g VALUES
 ('ENG1', '104', '2026-12-01'),
 ('ENG1', '101', '2026-12-07'),
 ('ENG1', ' 102 ', '2026-12-07');

-- Risks: risk units and L3 risks share risk instance ids (';' or ',' separated).
-- Expected: RU1-R10 (2 shared: RI1, RI2), RU1-R20 (RI1), RU2-R20 (RI3). R30 shares nothing.
CREATE TABLE IF NOT EXISTS aur_map_test.risk_unit_master (risk_unit_code varchar PRIMARY KEY, is_active bool NOT NULL DEFAULT true);
INSERT INTO aur_map_test.risk_unit_master VALUES ('RU1', true), ('RU2', true) ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS aur_map_test.risk_master (risk_code varchar PRIMARY KEY, is_active bool NOT NULL DEFAULT true);
INSERT INTO aur_map_test.risk_master VALUES ('R10', true), ('R20', true), ('R30', true) ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS audit_foundational.archer_risk_unit_lvl3_g (risk_unit_level_3_id text, risk_instances text, as_of_date text);
TRUNCATE audit_foundational.archer_risk_unit_lvl3_g;
INSERT INTO audit_foundational.archer_risk_unit_lvl3_g VALUES
 ('RU1', 'RI1; RI2', '2026-12-07'),
 ('RU2', 'RI3',      '2026-12-07');
CREATE TABLE IF NOT EXISTS audit_foundational.archer_risk_taxonomy_g (risk_taxonomy_id varchar(255), risk_instances text, as_of_date date);
TRUNCATE audit_foundational.archer_risk_taxonomy_g;
INSERT INTO audit_foundational.archer_risk_taxonomy_g VALUES
 ('R10', 'RI1;RI2;RI9', '2026-12-07'),
 ('R20', 'RI3, RI1',    '2026-12-07'),
 ('R30', 'RI4',         '2026-12-07');
