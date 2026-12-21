-- Two checks for EST_MODEL_MAPPING, in plain SQL (independent of the service), with the same rules as the job:
-- active models, latest RMG row per model, owners matched on first name (RMG FIRST_ONLY vs Archer FIRST_LAST),
-- active employees of the latest snapshot, active ESTs. Change the formats here if you change them in config.

-- ---------- A. One EST: which models should it get, through which employees, and are they in the mapping? ----------
WITH params AS (
    SELECT '9001'::text AS business_function_id                     -- <== put the EST (L4 business function) id here
),
expected AS (                                                       -- every pair the rules produce
    SELECT est.est_business_func_id::text AS business_function_id, m.model_id::text AS model_id,
           COUNT(DISTINCT emp.employee_id) AS employee_count,
           string_agg(DISTINCT emp.employee_id || ' ' || emp.employee_name, '; ') AS matched_employees
    FROM aur_map_test.model_master m
    JOIN (SELECT r.*, RANK() OVER (PARTITION BY UPPER(TRIM(r.model_id::text)) ORDER BY r.as_of_date DESC NULLS LAST) AS rnk
          FROM audit_foundational.rmg_model_inventory_g r) rmg                  -- latest RMG row(s) per model
      ON rmg.rnk = 1 AND UPPER(TRIM(rmg.model_id::text)) = UPPER(TRIM(m.model_id::text))
    CROSS JOIN LATERAL unnest(aur_transformation.match_keys(rmg.model_owners, 'FIRST_ONLY', 'FIRST')) AS owner_key
    JOIN (SELECT e.*, k AS name_key                                             -- active employees, latest snapshot
          FROM audit_foundational.archer_or_employee_mapping_g e,
               unnest(aur_transformation.match_keys(e.employee_name, 'FIRST_LAST', 'FIRST')) AS k
          WHERE UPPER(TRIM(e.employee_status)) = 'A'
            AND e.as_of_date = (SELECT MAX(as_of_date) FROM audit_foundational.archer_or_employee_mapping_g)) emp
      ON emp.name_key = owner_key
    JOIN aur_map_test.est_master est
      ON UPPER(TRIM(est.est_service_id::text)) = UPPER(TRIM(emp.service_id::text)) AND est.is_active
    WHERE m.is_active
    GROUP BY est.est_business_func_id, m.model_id
)
SELECT x.business_function_id, x.model_id, x.employee_count, x.matched_employees,
       CASE WHEN mm.id IS NULL THEN 'MISSING' WHEN mm.is_active THEN 'ACTIVE' ELSE 'INACTIVE' END AS in_est_model_mapping,
       (mm.evidence ->> 'count')::int AS mapping_count
FROM expected x
JOIN params p ON x.business_function_id = p.business_function_id
LEFT JOIN aur_map_test.est_model_mapping mm
       ON mm.business_function_id = x.business_function_id AND mm.model_id = x.model_id
UNION ALL                                                            -- active rows the rules do not produce
SELECT mm.business_function_id, mm.model_id, NULL, NULL, 'EXTRA (in mapping, not expected)', (mm.evidence ->> 'count')::int
FROM aur_map_test.est_model_mapping mm
JOIN params p ON mm.business_function_id = p.business_function_id
WHERE mm.is_active
  AND NOT EXISTS (SELECT 1 FROM expected x WHERE x.business_function_id = mm.business_function_id AND x.model_id = mm.model_id)
ORDER BY 1, 2;

-- ---------- B. Everything: expected pairs vs active rows in est_model_mapping. All three counts 0 = correct. ----------
WITH expected AS (                                                       -- every pair the rules produce
    SELECT est.est_business_func_id::text AS business_function_id, m.model_id::text AS model_id,
           COUNT(DISTINCT emp.employee_id) AS employee_count,
           string_agg(DISTINCT emp.employee_id || ' ' || emp.employee_name, '; ') AS matched_employees
    FROM aur_map_test.model_master m
    JOIN (SELECT r.*, RANK() OVER (PARTITION BY UPPER(TRIM(r.model_id::text)) ORDER BY r.as_of_date DESC NULLS LAST) AS rnk
          FROM audit_foundational.rmg_model_inventory_g r) rmg                  -- latest RMG row(s) per model
      ON rmg.rnk = 1 AND UPPER(TRIM(rmg.model_id::text)) = UPPER(TRIM(m.model_id::text))
    CROSS JOIN LATERAL unnest(aur_transformation.match_keys(rmg.model_owners, 'FIRST_ONLY', 'FIRST')) AS owner_key
    JOIN (SELECT e.*, k AS name_key                                             -- active employees, latest snapshot
          FROM audit_foundational.archer_or_employee_mapping_g e,
               unnest(aur_transformation.match_keys(e.employee_name, 'FIRST_LAST', 'FIRST')) AS k
          WHERE UPPER(TRIM(e.employee_status)) = 'A'
            AND e.as_of_date = (SELECT MAX(as_of_date) FROM audit_foundational.archer_or_employee_mapping_g)) emp
      ON emp.name_key = owner_key
    JOIN aur_map_test.est_master est
      ON UPPER(TRIM(est.est_service_id::text)) = UPPER(TRIM(emp.service_id::text)) AND est.is_active
    WHERE m.is_active
    GROUP BY est.est_business_func_id, m.model_id
),
actual AS (
    SELECT business_function_id, model_id, (evidence ->> 'count')::int AS employee_count
    FROM aur_map_test.est_model_mapping WHERE is_active
),
missing AS (SELECT business_function_id, model_id FROM expected EXCEPT SELECT business_function_id, model_id FROM actual),
extra   AS (SELECT business_function_id, model_id FROM actual EXCEPT SELECT business_function_id, model_id FROM expected),
wrong_count AS (
    SELECT x.business_function_id, x.model_id
    FROM expected x JOIN actual a USING (business_function_id, model_id)
    WHERE a.employee_count IS DISTINCT FROM x.employee_count
)
SELECT 'MISSING (expected, not in mapping)' AS problem, business_function_id, model_id, COUNT(*) OVER () AS total FROM missing
UNION ALL
SELECT 'EXTRA (in mapping, not expected)', business_function_id, model_id, COUNT(*) OVER () FROM extra
UNION ALL
SELECT 'WRONG EVIDENCE COUNT', business_function_id, model_id, COUNT(*) OVER () FROM wrong_count
UNION ALL
SELECT 'SUMMARY: expected / active in mapping', (SELECT COUNT(*) FROM expected)::text, (SELECT COUNT(*) FROM actual)::text, 0
ORDER BY 1, 2, 3;
