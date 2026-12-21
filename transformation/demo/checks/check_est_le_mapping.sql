-- =====================================================================================================
-- Check EST_LE_MAPPING against its rules, in plain SQL (it does not use the service).
-- How to run: execute the whole file in one session (DBeaver: Execute SQL Script, Alt+X).
--   1 and 2 create two temp views (gone when you disconnect), 3 lists pairs, 4 is the summary.
-- Correct = section 4 shows only OK rows.
--
-- Rules (the same as the config in 09_mapping_changes.sql; change both together):
--   EST  est_master                    active ESTs
--   EMP  archer_or_employee_mapping_g  rows of the latest as_of_date, employee_status = 'A'
--   LE   legal_entity_master           active legal entities
--   EST.est_service_id = EMP.service_id; EMP.employee_le_code = LE.le_code.
--   Count = distinct employees behind each (EST, LE) pair.
-- Every value is read as a list ("a, b" or one value) through aur_transformation.match_keys, like the job.
-- =====================================================================================================

-- ---------- 1. Expected pairs: what the rules produce ----------
CREATE OR REPLACE TEMP VIEW expected_est_le AS
WITH est AS (                                                      -- active ESTs, one row per service id
    SELECT s.est_business_func_id, sk AS service_key
    FROM aur_map_test.est_master s,
         unnest(aur_transformation.match_keys(s.est_service_id::text, 'VALUE', 'FULL')) AS sk
    WHERE UPPER(TRIM(s.is_active::text)) = 'TRUE'
),
emp AS (                                                           -- active employees of the latest snapshot
    SELECT e.employee_id, e.employee_name, sk AS service_key, lk AS le_key
    FROM audit_foundational.archer_or_employee_mapping_g e,
         unnest(aur_transformation.match_keys(e.service_id::text, 'VALUE', 'FULL')) AS sk,
         unnest(aur_transformation.match_keys(e.employee_le_code::text, 'VALUE', 'FULL')) AS lk
    WHERE e.as_of_date = (SELECT MAX(as_of_date) FROM audit_foundational.archer_or_employee_mapping_g)
      AND UPPER(TRIM(e.employee_status::text)) = 'A'
),
le AS (                                                            -- active legal entities
    SELECT l.le_code, lk AS le_key
    FROM aur_map_test.legal_entity_master l,
         unnest(aur_transformation.match_keys(l.le_code::text, 'VALUE', 'FULL')) AS lk
    WHERE UPPER(TRIM(l.is_active::text)) = 'TRUE'
)
SELECT est.est_business_func_id::text AS business_function_id,
       le.le_code::text               AS le_code,
       COUNT(DISTINCT emp.employee_id::text) AS expected_count,                     -- what evidence.count should be
       string_agg(DISTINCT emp.employee_id || ' ' || emp.employee_name, '; ') AS matched_by
FROM est
JOIN emp USING (service_key)
JOIN le USING (le_key)
GROUP BY 1, 2;

-- ---------- 2. Expected pairs side by side with every row of est_legal_entity_mapping ----------
CREATE OR REPLACE TEMP VIEW check_est_le AS
SELECT COALESCE(x.business_function_id, t.business_function_id::text) AS business_function_id,
       COALESCE(x.le_code, t.le_code::text)                           AS le_code,
       x.expected_count,
       (t.evidence ->> 'count')::int                                  AS mapping_count,
       CASE WHEN x.le_code IS NULL AND t.is_active THEN 'EXTRA: active in mapping, rules do not produce it'
            WHEN x.le_code IS NULL                 THEN 'OK (inactive)'
            WHEN t.le_code IS NULL                 THEN 'MISSING: not in mapping'
            WHEN NOT t.is_active                   THEN 'INACTIVE: should be active'
            WHEN (t.evidence ->> 'count')::int IS DISTINCT FROM x.expected_count THEN 'WRONG COUNT'
            ELSE 'OK' END                                             AS result,
       x.matched_by
FROM expected_est_le x
FULL JOIN aur_map_test.est_legal_entity_mapping t
       ON t.business_function_id::text = x.business_function_id AND t.le_code::text = x.le_code;

-- ---------- 3. Pairs: one EST, one LE, or everything (NULL = all). Problems first. ----------
WITH p AS (SELECT '9001'::text AS business_function_id,           -- <== EST (L4 business function id) or NULL
                  NULL::text   AS le_code)                        -- <== LE code or NULL
SELECT c.*
FROM check_est_le c, p
WHERE (p.business_function_id IS NULL OR c.business_function_id = p.business_function_id)
  AND (p.le_code IS NULL OR c.le_code = p.le_code)
ORDER BY c.result LIKE 'OK%', c.business_function_id, c.le_code;

-- ---------- 4. Summary: correct = only OK rows ----------
SELECT result, COUNT(*) AS pairs FROM check_est_le GROUP BY result ORDER BY result;
