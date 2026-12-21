-- Check one model by hand: which ESTs should get it as a recommendation, through which employees, and whether
-- est_model_mapping has that pair. Plain SQL, independent of the service. Put the model id in "params".
-- Same rules as EST_MODEL_MAPPING: latest RMG row of the model, owners split on ',' or ';', matched on first name
-- (RMG FIRST_ONLY vs Archer FIRST_LAST, via match_keys), active employees of the latest snapshot, active ESTs.
WITH params AS (
    SELECT 'M1'::text AS model_id                                   -- <== put the model id here
),
model AS (                                                          -- the model in the master (active or not)
    SELECT m.model_id, m.is_active AS model_active
    FROM aur_map_test.model_master m, params p
    WHERE TRIM(m.model_id::text) = TRIM(p.model_id)
),
rmg AS (                                                            -- latest RMG row(s) of the model
    SELECT r.model_id, r.model_owners, r.as_of_date
    FROM audit_foundational.rmg_model_inventory_g r, params p
    WHERE TRIM(r.model_id::text) = TRIM(p.model_id)
      AND r.as_of_date = (SELECT MAX(x.as_of_date) FROM audit_foundational.rmg_model_inventory_g x
                          WHERE TRIM(x.model_id::text) = TRIM(p.model_id))
),
owner_keys AS (                                                     -- one row per owner first name
    SELECT DISTINCT k AS name_key
    FROM rmg, unnest(aur_transformation.match_keys(rmg.model_owners, 'FIRST_ONLY', 'FIRST')) AS k
),
employees AS (                                                      -- active employees, latest snapshot
    SELECT e.employee_id, e.employee_name, e.service_id, k AS name_key
    FROM audit_foundational.archer_or_employee_mapping_g e,
         unnest(aur_transformation.match_keys(e.employee_name, 'FIRST_LAST', 'FIRST')) AS k
    WHERE UPPER(TRIM(e.employee_status)) = 'A'
      AND e.as_of_date = (SELECT MAX(as_of_date) FROM audit_foundational.archer_or_employee_mapping_g)
),
expected AS (                                                       -- owner -> employee -> active EST
    SELECT est.est_business_func_id, est.est_name,
           string_agg(DISTINCT emp.employee_id || ' ' || emp.employee_name, '; ') AS matched_employees,
           COUNT(DISTINCT emp.employee_id) AS employee_count
    FROM owner_keys o
    JOIN employees emp ON emp.name_key = o.name_key
    JOIN aur_map_test.est_master est ON TRIM(est.est_service_id::text) = TRIM(emp.service_id::text) AND est.is_active
    GROUP BY est.est_business_func_id, est.est_name
)
SELECT (SELECT model_id FROM params)        AS model_id,
       (SELECT model_active FROM model)     AS model_active,        -- false/NULL: no mapping is expected at all
       (SELECT string_agg(model_owners, ' | ') FROM rmg) AS rmg_owners,
       x.est_business_func_id, x.est_name, x.employee_count, x.matched_employees,
       CASE WHEN mm.id IS NULL THEN 'MISSING' WHEN mm.is_active THEN 'ACTIVE' ELSE 'INACTIVE' END AS in_est_model_mapping,
       mm.evidence
FROM expected x
LEFT JOIN aur_map_test.est_model_mapping mm
       ON mm.business_function_id = x.est_business_func_id::text AND mm.model_id = (SELECT model_id FROM params)
ORDER BY x.employee_count DESC, x.est_business_func_id;
