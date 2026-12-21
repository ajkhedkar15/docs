# Transformation V2

**New to this code? Start with [DEV_GUIDE.md](DEV_GUIDE.md)**: how it works, how to add a master, a mapping or an AE
attribute type, and how to test. Mapping check scripts: `demo/checks/`.

A simpler rewrite of `aur_map_tran_svc`: config-driven jobs from controller to entity, in package
`com.ss.corp.map.trans.v2`, so it can sit next to the old classes until they are removed.

## How a run works

```
TransformationControllerV2        POST /api/v2/transformations/jobs/{jobCode}/run
  -> TransformationJobServiceV2   opens the audit row, runs the job in the background
     -> TransformationConfigServiceV2   reads job, sources, columns, filters, joins (JPA repositories)
     -> JobRunner                 one transaction: lock, count, check sources, report, load, safety checks, deactivate
        -> JobSql                 builds each SQL statement from the config (SqlPartsBuilder, SqlExpressions)
     -> TransformationAuditServiceV2    closes the audit row, writes transformation_error rows
```

## Endpoints

| Method | Path | What it does |
|---|---|---|
| POST | `/api/v2/transformations/jobs/{jobCode}/run` | Start one job in the background; returns its tran_id |
| POST | `/api/v2/transformations/run?jobType=MASTER\|MAPPING\|ALL` | Start all enabled jobs of a type, in dependency order |
| POST | `/api/v2/transformations/jobs/{jobCode}/dry-run` | Run and roll back; returns the counts |
| GET | `/api/v2/transformations/jobs/{jobCode}/sql` | The SQL the job would run |
| GET | `/api/v2/transformations/jobs/{jobCode}/logic` | The job's business logic in plain English: sources, joins, filters, column rules, steps |
| GET | `/api/v2/transformations/jobs/{jobCode}/runs` | Last 20 runs |
| GET | `/api/v2/transformations/runs/{tranId}` | One run's audit row |
| GET | `/api/v2/transformations/runs/{tranId}/errors` | One run's error rows |

## Copying into the real service

Copy everything under `src/main/java/com/ss/corp/map/trans/v2/` **except** `TransformationV2Application.java`.
Then check:
1. `entity/Tables.java`: the schema of the config and audit tables (`aur_transformation` in DBeaver).
2. `transformation.v2.excluded-jobs` in your application.yml (defaults to none). Set it to
   `AE_MASTER_LOAD,AE_ATTRIBUTE_LOAD` while those jobs still need the old Java handlers.
3. If your `@SpringBootApplication` limits `@EnableJpaRepositories` / `@EntityScan` packages, add
   `com.ss.corp.map.trans.v2.repository` and `com.ss.corp.map.trans.v2.entity`.

## Running it on its own

```
psql -d audit_ai_hub -f demo/01_config_tables.sql -f demo/02_target_tables.sql -f demo/03_sample_config_and_data.sql
mvn spring-boot:run          # DB_URL / DB_USER / DB_PASSWORD, defaults to localhost postgres/postgres
curl -X POST "localhost:8080/api/v2/transformations/run?jobType=ALL"
```
The demo seeds EST_MASTER_LOAD, LEGAL_ENTITY_MASTER_LOAD and EST_LE_MAPPING with their live config.

## Notes added later

- **Transforms** `SPLIT_ARRAY` ("A, B" -> `{A,B}`) and `FALLBACK` (blank -> the column named in `constant_value`, same alias).
- **SYNC status**: optional `job_config.inactive_status_column` / `inactive_status_value`; SYNC deactivation sets that column too (AE: `ae_status = 'Inactive'`).
- **AE_MASTER_LOAD** is a plain config job (no handler). DB and config changes: `demo/05_auditable_entity_changes.sql`.
- **LE parent/child** is a handler (`le_parent_child`, `LegalEntityParentChildHandler`). It rebuilds `le_parent_child_mapping`; unresolved children are UNMATCHED error rows.
- **Error rows** are saved after the audit row in their own transaction; if that fails, the run stays SUCCESS with a warning.
- **GET /jobs/{jobCode}/logic** explains a job in plain English, from config.

### AE attributes (AE_ATTRIBUTE_LOAD, handler `ae_attribute`)
- New `load_mode = HANDLER`: the engine reads the source with the job's filters and column config and reports
  blank/duplicate keys; the handler writes the target. Steps 2 and 6-9 are skipped.
- `AeAttributeHandler` runs 5 SQL steps: build tags (temp table, type mapping, metadata JSON via the DB function `ae_attribute_metadata`),
  resolve each tag against its master (one UPDATE per rule), upsert on the natural key (M7 only, version + 1),
  inactivate removed tags (limited by max_drop_percent), report UNMATCHED / AMBIGUOUS / unknown-AE tags.
- Config: `aur_transformation.ae_attribute_type_mapping` (replaces AttributeTypeMappingEnum) and
  `aur_transformation.ae_attribute_resolution_config`. Schema name lives only in `Tables.SCHEMA`.
- Scripts: `demo/06_ae_attribute_demo.sql` (local demo data), `demo/07_ae_attribute_changes.sql` (run on your DB).

### Recommendation mappings (config only)
EST to LE, Applications, Models, Third Parties and Risk Unit to Risk are plain MAPPING jobs: no handler, no Java per type.
A new attribute type needs only config rows. Two generic features make that possible:
- **Join normalize `LIST`**: each side of the join is read as a list (one value, or values split on `,` / `;`),
  upper-cased, and the join matches on any shared value. A side can name several columns
  (`business_sme_emp_id, business_authorizing_svp_emp_id`): their values form one list.
  `left_format` / `right_format` say what each side holds: `VALUE` (default), `EMPLOYEE_ID`, `EMAIL`, `FIRST_LAST`
  ("John A. Smith"), `LAST_FIRST` ("Smith, John"; list separator `;` only), `FIRST_ONLY`, `LAST_ONLY`. Names are compared
  on first + last name, or on first / last only when one side has only that. The DB function `match_keys` does it.
  Each key becomes its own row in the source CTE (column `list__<column>`), so the join is a plain `=`.
- **Column transform `EVIDENCE`**: `constant_value` holds the fixed JSON (ruleCode, relationshipPath, source) and the
  engine adds `"count"` = distinct values of `source_column` behind the row (employees, or `list__risk_instances`).
  With an EVIDENCE column the rows are grouped by the business key, so each (EST, target) pair is written once.
- Every attribute source uses `latest_mode = PER_KEY_LATEST` (latest as_of_date per key; ties are all kept).
- Scripts: `demo/09_mapping_changes.sql` (functions, constraints, mapping tables, config of the 5 jobs; run on your DB),
  `demo/10_mapping_demo.sql` (local demo data; run before 09).
- **No table names in Java.** Every source, target and lookup table comes from config. A handler's lookup table is
  its job's one JOINED source without a join (`JobDefinition.referenceSource()`): `legal_entity_master` for
  LE parent/child (now its own job `LE_PARENT_CHILD_MAPPING`, target `le_parent_child_mapping`) and `auditable_entity`
  for AE attributes. Only the config schema (`Tables.SCHEMA`) is in code, because the JPA config entities need it.
  Script: `demo/11_handler_tables_from_config.sql` (run after 09).
