-- =====================================================================================================
-- Check RISK_UNIT_RISK_MAPPING against its rules, in plain SQL (it does not use the service).
-- How to run: execute the whole file in one session (DBeaver: Execute SQL Script, Alt+X).
--   1 and 2 create two temp views (gone when you disconnect), 3 lists pairs, 4 is the summary.
-- Correct = section 4 shows only OK rows.
--
-- Rules (the same as the config in 09_mapping_changes.sql; change both together):
--   RU   risk_unit_master          active risk units
--   RUS  archer_risk_unit_lvl3_g   latest row(s) per risk_unit_level_3_id (as_of_date)
--   RTX  archer_risk_taxonomy_g    latest row(s) per risk_taxonomy_id (as_of_date)
--   RISK risk_master               active risks
--   RU.risk_unit_code = RUS.risk_unit_level_3_id; RUS.risk_instances shares an instance with RTX.risk_instances;
--   RTX.risk_taxonomy_id = RISK.risk_code. Count = distinct shared risk instances behind each (unit, risk) pair.
-- Every value is read as a list ("a, b" or one value) through aur_transformation.match_keys, like the job.
-- =====================================================================================================

-- ---------- 1. Expected pairs: what the rules produce ----------
CREATE OR REPLACE TEMP VIEW expected_risk_unit_risk AS
WITH ru AS (                                                       -- active risk units
    SELECT u.risk_unit_code, uk AS unit_key
    FROM aur_map_test.risk_unit_master u,
         unnest(aur_transformation.match_keys(u.risk_unit_code::text, 'VALUE', 'FULL')) AS uk
    WHERE UPPER(TRIM(u.is_active::text)) = 'TRUE'
),
rus AS (                                                           -- latest row(s) per unit, one row per risk instance
    SELECT uk AS unit_key, ik AS instance
    FROM (SELECT x.*, RANK() OVER (PARTITION BY TRIM(x.risk_unit_level_3_id::text) ORDER BY x.as_of_date DESC NULLS LAST) AS rnk
          FROM audit_foundational.archer_risk_unit_lvl3_g x
          WHERE NULLIF(TRIM(x.risk_unit_level_3_id::text), '') IS NOT NULL) r,
         unnest(aur_transformation.match_keys(r.risk_unit_level_3_id::text, 'VALUE', 'FULL')) AS uk,
         unnest(aur_transformation.match_keys(r.risk_instances::text, 'VALUE', 'FULL')) AS ik
    WHERE r.rnk = 1
),
rtx AS (                                                           -- latest row(s) per taxonomy id, one row per risk instance
    SELECT rk AS risk_key, ik AS instance
    FROM (SELECT x.*, RANK() OVER (PARTITION BY TRIM(x.risk_taxonomy_id::text) ORDER BY x.as_of_date DESC NULLS LAST) AS rnk
          FROM audit_foundational.archer_risk_taxonomy_g x
          WHERE NULLIF(TRIM(x.risk_taxonomy_id::text), '') IS NOT NULL) r,
         unnest(aur_transformation.match_keys(r.risk_taxonomy_id::text, 'VALUE', 'FULL')) AS rk,
         unnest(aur_transformation.match_keys(r.risk_instances::text, 'VALUE', 'FULL')) AS ik
    WHERE r.rnk = 1
),
risk AS (                                                          -- active risks
    SELECT k.risk_code, rk AS risk_key
    FROM aur_map_test.risk_master k,
         unnest(aur_transformation.match_keys(k.risk_code::text, 'VALUE', 'FULL')) AS rk
    WHERE UPPER(TRIM(k.is_active::text)) = 'TRUE'
)
SELECT ru.risk_unit_code::text AS risk_unit_code,
       risk.risk_code::text    AS risk_code,
       COUNT(DISTINCT rus.instance) AS expected_count,                               -- what evidence.count should be
       string_agg(DISTINCT rus.instance, '; ') AS matched_by
FROM ru
JOIN rus USING (unit_key)
JOIN rtx USING (instance)
JOIN risk USING (risk_key)
GROUP BY 1, 2;

-- ---------- 2. Expected pairs side by side with every row of risk_unit_risk_mapping ----------
CREATE OR REPLACE TEMP VIEW check_risk_unit_risk AS
SELECT COALESCE(x.risk_unit_code, t.risk_unit_code::text) AS risk_unit_code,
       COALESCE(x.risk_code, t.risk_code::text)           AS risk_code,
       x.expected_count,
       (t.evidence ->> 'count')::int                      AS mapping_count,
       CASE WHEN x.risk_code IS NULL AND t.is_active THEN 'EXTRA: active in mapping, rules do not produce it'
            WHEN x.risk_code IS NULL                 THEN 'OK (inactive)'
            WHEN t.risk_code IS NULL                 THEN 'MISSING: not in mapping'
            WHEN NOT t.is_active                     THEN 'INACTIVE: should be active'
            WHEN (t.evidence ->> 'count')::int IS DISTINCT FROM x.expected_count THEN 'WRONG COUNT'
            ELSE 'OK' END                                 AS result,
       x.matched_by
FROM expected_risk_unit_risk x
FULL JOIN aur_map_test.risk_unit_risk_mapping t
       ON t.risk_unit_code::text = x.risk_unit_code AND t.risk_code::text = x.risk_code;

-- ---------- 3. Pairs: one risk unit, one risk, or everything (NULL = all). Problems first. ----------
WITH p AS (SELECT NULL::text AS risk_unit_code,                   -- <== risk unit code or NULL
                  NULL::text AS risk_code)                        -- <== risk code or NULL
SELECT c.*
FROM check_risk_unit_risk c, p
WHERE (p.risk_unit_code IS NULL OR c.risk_unit_code = p.risk_unit_code)
  AND (p.risk_code IS NULL OR c.risk_code = p.risk_code)
ORDER BY c.result LIKE 'OK%', c.risk_unit_code, c.risk_code;

-- ---------- 4. Summary: correct = only OK rows ----------
SELECT result, COUNT(*) AS pairs FROM check_risk_unit_risk GROUP BY result ORDER BY result;
