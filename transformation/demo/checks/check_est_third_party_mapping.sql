-- =====================================================================================================
-- Check EST_THIRD_PARTY_MAPPING against its rules, in plain SQL (it does not use the service).
-- How to run: execute the whole file in one session (DBeaver: Execute SQL Script, Alt+X).
--   1 and 2 create two temp views (gone when you disconnect), 3 lists pairs, 4 is the summary.
-- Correct = section 4 shows only OK rows.
--
-- Rules (the same as the config in 09_mapping_changes.sql; change both together):
--   TPRM trpm_master                   active engagements
--   TP   archer_third_parties_g        latest row(s) per engagement_id (as_of_date)
--   EMP  archer_or_employee_mapping_g  rows of the latest as_of_date, employee_status = 'A'
--   EST  est_master                    active ESTs
--   TPRM.trpm_id = TP.engagement_id; TP.engagement_manager_id = EMP.employee_id;
--   EMP.service_id = EST.est_service_id. Count = distinct employees behind each (EST, engagement) pair.
-- Every value is read as a list ("a, b" or one value) through aur_transformation.match_keys, like the job.
-- =====================================================================================================

-- ---------- 1. Expected pairs: what the rules produce ----------
CREATE OR REPLACE TEMP VIEW expected_est_third_party AS
WITH tprm AS (                                                     -- active engagements
    SELECT m.trpm_id, gk AS engagement_key
    FROM aur_map_test.trpm_master m,
         unnest(aur_transformation.match_keys(m.trpm_id::text, 'VALUE', 'FULL')) AS gk
    WHERE UPPER(TRIM(m.is_active::text)) = 'TRUE'
),
tp AS (                                                            -- latest Archer row(s) per engagement, one row per manager id
    SELECT gk AS engagement_key, ek AS employee_key
    FROM (SELECT x.*, RANK() OVER (PARTITION BY TRIM(x.engagement_id::text) ORDER BY x.as_of_date DESC NULLS LAST) AS rnk
          FROM audit_foundational.archer_third_parties_g x
          WHERE NULLIF(TRIM(x.engagement_id::text), '') IS NOT NULL) r,
         unnest(aur_transformation.match_keys(r.engagement_id::text, 'VALUE', 'FULL')) AS gk,
         unnest(aur_transformation.match_keys(r.engagement_manager_id::text, 'EMPLOYEE_ID', 'FULL')) AS ek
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
       tprm.trpm_id::text             AS engagement_id,
       COUNT(DISTINCT emp.employee_id::text) AS expected_count,                     -- what evidence.count should be
       string_agg(DISTINCT emp.employee_id || ' ' || emp.employee_name, '; ') AS matched_by
FROM tprm
JOIN tp USING (engagement_key)
JOIN emp USING (employee_key)
JOIN est USING (service_key)
GROUP BY 1, 2;

-- ---------- 2. Expected pairs side by side with every row of est_third_party_mapping ----------
CREATE OR REPLACE TEMP VIEW check_est_third_party AS
SELECT COALESCE(x.business_function_id, t.business_function_id::text) AS business_function_id,
       COALESCE(x.engagement_id, t.engagement_id::text)               AS engagement_id,
       x.expected_count,
       (t.evidence ->> 'count')::int                                  AS mapping_count,
       CASE WHEN x.engagement_id IS NULL AND t.is_active THEN 'EXTRA: active in mapping, rules do not produce it'
            WHEN x.engagement_id IS NULL                 THEN 'OK (inactive)'
            WHEN t.engagement_id IS NULL                 THEN 'MISSING: not in mapping'
            WHEN NOT t.is_active                         THEN 'INACTIVE: should be active'
            WHEN (t.evidence ->> 'count')::int IS DISTINCT FROM x.expected_count THEN 'WRONG COUNT'
            ELSE 'OK' END                                             AS result,
       x.matched_by
FROM expected_est_third_party x
FULL JOIN aur_map_test.est_third_party_mapping t
       ON t.business_function_id::text = x.business_function_id AND t.engagement_id::text = x.engagement_id;

-- ---------- 3. Pairs: one EST, one engagement, or everything (NULL = all). Problems first. ----------
WITH p AS (SELECT '9001'::text AS business_function_id,           -- <== EST (L4 business function id) or NULL
                  NULL::text   AS engagement_id)                  -- <== engagement (TPRM) id or NULL
SELECT c.*
FROM check_est_third_party c, p
WHERE (p.business_function_id IS NULL OR c.business_function_id = p.business_function_id)
  AND (p.engagement_id IS NULL OR c.engagement_id = p.engagement_id)
ORDER BY c.result LIKE 'OK%', c.business_function_id, c.engagement_id;

-- ---------- 4. Summary: correct = only OK rows ----------
SELECT result, COUNT(*) AS pairs FROM check_est_third_party GROUP BY result ORDER BY result;
