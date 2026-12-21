-- =====================================================================================================
-- Check EST_APPLICATION_MAPPING against its rules, in plain SQL (it does not use the service).
-- How to run: execute the whole file in one session (DBeaver: Execute SQL Script, Alt+X).
--   1 and 2 create two temp views (gone when you disconnect), 3 lists pairs, 4 is the summary.
-- Correct = section 4 shows only OK rows.
--
-- Rules (the same as the config in 09_mapping_changes.sql; change both together):
--   APP  application_master            active applications
--   AIW  snow_aiw_applications_g       latest row(s) per application_code (as_of_date)
--   EMP  archer_or_employee_mapping_g  rows of the latest as_of_date, employee_status = 'A'
--   EST  est_master                    active ESTs
--   APP.app_code = AIW.application_code; AIW business SME id or authorizing SVP id = EMP.employee_id;
--   EMP.service_id = EST.est_service_id. Count = distinct employees behind each (EST, application) pair.
-- Every value is read as a list ("a, b" or one value) through aur_transformation.match_keys, like the job.
-- =====================================================================================================

-- ---------- 1. Expected pairs: what the rules produce ----------
CREATE OR REPLACE TEMP VIEW expected_est_application AS
WITH app AS (                                                      -- active applications
    SELECT a.app_code, ak AS app_key
    FROM aur_map_test.application_master a,
         unnest(aur_transformation.match_keys(a.app_code::text, 'VALUE', 'FULL')) AS ak
    WHERE UPPER(TRIM(a.is_active::text)) = 'TRUE'
),
aiw AS (                                                           -- latest AIW row(s) per application, one row per SME/SVP id
    SELECT ak AS app_key, ek AS employee_key
    FROM (SELECT x.*, RANK() OVER (PARTITION BY TRIM(x.application_code::text) ORDER BY x.as_of_date DESC NULLS LAST) AS rnk
          FROM audit_foundational.snow_aiw_applications_g x
          WHERE NULLIF(TRIM(x.application_code::text), '') IS NOT NULL) r,
         unnest(aur_transformation.match_keys(r.application_code::text, 'VALUE', 'FULL')) AS ak,
         unnest(aur_transformation.match_keys(concat_ws(';', r.business_sme_emp_id::text, r.business_authorizing_svp_emp_id::text),
                                              'EMPLOYEE_ID', 'FULL')) AS ek
    WHERE r.rnk = 1
),
emp AS (                                                           -- active employees of the latest snapshot
    SELECT e.employee_id, e.employee_name, ek AS employee_key, sk AS service_key
    FROM audit_foundational.archer_or_employee_mapping_g e,
         unnest(aur_transformation.match_keys(e.employee_id::text, 'EMPLOYEE_ID', 'FULL')) AS ek,
         unnest(aur_transformation.match_keys(e.service_id::text, 'VALUE', 'FULL')) AS sk
    WHERE e.as_of_date = (SELECT MAX(as_of_date) FROM audit_foundational.archer_or_employee_mapping_g)
      AND UPPER(TRIM(e.employee_status::text)) = 'A'
),
est AS (                                                           -- active ESTs, one row per service id
    SELECT s.est_business_func_id, sk AS service_key
    FROM aur_map_test.est_master s,
         unnest(aur_transformation.match_keys(s.est_service_id::text, 'VALUE', 'FULL')) AS sk
    WHERE UPPER(TRIM(s.is_active::text)) = 'TRUE'
)
SELECT est.est_business_func_id::text AS business_function_id,
       app.app_code::text             AS app_code,
       COUNT(DISTINCT emp.employee_id::text) AS expected_count,                     -- what evidence.count should be
       string_agg(DISTINCT emp.employee_id || ' ' || emp.employee_name, '; ') AS matched_by
FROM app
JOIN aiw USING (app_key)
JOIN emp USING (employee_key)
JOIN est USING (service_key)
GROUP BY 1, 2;

-- ---------- 2. Expected pairs side by side with every row of est_application_mapping ----------
CREATE OR REPLACE TEMP VIEW check_est_application AS
SELECT COALESCE(x.business_function_id, t.business_function_id::text) AS business_function_id,
       COALESCE(x.app_code, t.app_code::text)                         AS app_code,
       x.expected_count,
       (t.evidence ->> 'count')::int                                  AS mapping_count,
       CASE WHEN x.app_code IS NULL AND t.is_active THEN 'EXTRA: active in mapping, rules do not produce it'
            WHEN x.app_code IS NULL                 THEN 'OK (inactive)'
            WHEN t.app_code IS NULL                 THEN 'MISSING: not in mapping'
            WHEN NOT t.is_active                    THEN 'INACTIVE: should be active'
            WHEN (t.evidence ->> 'count')::int IS DISTINCT FROM x.expected_count THEN 'WRONG COUNT'
            ELSE 'OK' END                                             AS result,
       x.matched_by
FROM expected_est_application x
FULL JOIN aur_map_test.est_application_mapping t
       ON t.business_function_id::text = x.business_function_id AND t.app_code::text = x.app_code;

-- ---------- 3. Pairs: one EST, one application, or everything (NULL = all). Problems first. ----------
WITH p AS (SELECT '9001'::text AS business_function_id,           -- <== EST (L4 business function id) or NULL
                  NULL::text   AS app_code)                       -- <== application code or NULL
SELECT c.*
FROM check_est_application c, p
WHERE (p.business_function_id IS NULL OR c.business_function_id = p.business_function_id)
  AND (p.app_code IS NULL OR c.app_code = p.app_code)
ORDER BY c.result LIKE 'OK%', c.business_function_id, c.app_code;

-- ---------- 4. Summary: correct = only OK rows ----------
SELECT result, COUNT(*) AS pairs FROM check_est_application GROUP BY result ORDER BY result;
