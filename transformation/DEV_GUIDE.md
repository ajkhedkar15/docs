# Transformation Service V2: Developer Guide

This guide explains, in plain words, how the transformation service works and what you do to add or change a job.
Read it top to bottom once. After that, jump to the section you need.

---

## 1. What the service does

The service copies data from **source tables** (Archer, ServiceNow, RMG, MSI... synced into `audit_foundational`)
into **mAP tables** (`aur_map_test`): masters such as `est_master`, and mappings such as `est_model_mapping`.

Every job is described by **rows in config tables**. The Java code reads those rows, builds one SQL statement,
and runs it. So most changes are **config changes, not code changes**.

Three rules we follow:

1. **Config first.** If something can be said with config rows, it goes in config.
2. **Handler only when config can't do it.** Today there are only two handlers (AE attributes, LE parent/child).
3. **No table or schema names in Java.** Every table comes from config. The only name in code is the config
   schema itself, `aur_transformation`, in `entity/Tables.java` (JPA needs it).

---

## 2. The words we use

| Word | Meaning |
|---|---|
| **Job** | One load, e.g. `EST_MASTER_LOAD` or `EST_MODEL_MAPPING`. One row in `transformation_job_config`. |
| **Master job** (`job_type = MASTER`) | Loads a list of things: ESTs, legal entities, models... |
| **Mapping job** (`job_type = MAPPING`) | Loads pairs: EST to LE, EST to model, risk unit to risk... |
| **Source** | A table the job reads. Each has a short **alias** (`EMP`, `EST`, `RMG`). |
| **DRIVER** | The main source. Exactly one per job. Every row starts here. |
| **JOINED** | Any other source, joined to the driver (or to another joined source). |
| **Business key** | The column(s) that identify one target row, e.g. `est_business_func_id`, or `(business_function_id, model_id)`. |
| **Target** | The table the job writes. |
| **tran_id** | The id of one run. Every row the run writes gets it in `transformation_id`. |

---

## 3. Where the code is

Package `com.ss.corp.map.trans.v2`:

| Folder | What is in it | Do you normally change it? |
|---|---|---|
| `controller` | REST endpoints (`/run`, `/dry-run`, `/sql`, `/logic`, `/runs`). | Rarely |
| `service` | Reads config (`ConfigService`), starts runs (`JobService`), writes audit/error rows (`AuditService`), explains a job in English (`LogicService`). | Rarely |
| `engine` | Runs the steps of a job (`JobRunner`). No SQL here. | Rarely |
| `sql` | **All SQL, and only SQL.** `JobSql` (every job's statements, built from config by `SqlPartsBuilder` and `SqlExpressions`), `AeAttributeSql` (AE attribute handler), `LeParentChildSql` (LE parent/child handler). | To add a **new generic feature**, or a new handler's queries |
| `entity` / `repository` | JPA classes for the config and audit tables. | Only when a config table gets a new column |
| `handler` | Extra Java steps for jobs that config can't describe. They only call their `sql` class and run the result. | Only for a job that really needs one |
| `model` | Small records passed around (`JobDefinition`, `RunResult`...). | Rarely |

How one run flows:

```
POST /api/v2/transformations/jobs/{jobCode}/run
  TransformationControllerV2
   -> TransformationJobServiceV2     opens the audit row, runs in the background
      -> TransformationConfigServiceV2   loads all config rows of the job into one JobDefinition
      -> JobRunner                   runs the steps below in ONE transaction
         -> JobSql / SqlPartsBuilder builds the SQL from the config
         -> JobHandler (optional)    extra Java step
   -> TransformationAuditServiceV2   closes the audit row, saves error rows
```

### Which endpoint do I use?

All paths start with `/api/v2/transformations`. Swagger UI (`/swagger-ui.html`) shows the same descriptions.

| I want to... | Call | Example |
|---|---|---|
| Run **one** job | `POST /jobs/{jobCode}/run` | `POST /jobs/APPLICATION_MASTER_LOAD/run` |
| Run **all masters**, **all mappings** or **everything** | `POST /run?jobType=MASTER` / `MAPPING` / `ALL` | `POST /run?jobType=MAPPING` |
| Test one job without saving | `POST /jobs/{jobCode}/dry-run` | `POST /jobs/EST_LE_MAPPING/dry-run` |
| See a job's SQL | `GET /jobs/{jobCode}/sql` | `GET /jobs/EST_LE_MAPPING/sql` |
| Read a job's logic in English | `GET /jobs/{jobCode}/logic` | `GET /jobs/EST_LE_MAPPING/logic` |
| See a job's last 20 runs | `GET /jobs/{jobCode}/runs` | `GET /jobs/EST_LE_MAPPING/runs` |
| Check one run's status | `GET /runs/{tranId}` | the `tranId` a run returned |
| See one run's error rows | `GET /runs/{tranId}/errors` | |

Common mistakes:
- `jobType` is a **group**, not a job code. `/run?jobType=EST_LE_MAPPING` returns 400. Use `/jobs/EST_LE_MAPPING/run`.
- `/runs/...` is GET only. It reads a run; it never starts one.

---

## 4. The config tables (schema `aur_transformation`)

| Table | One row means | Key columns |
|---|---|---|
| `transformation_job_config` | One job | `job_code`, `job_type`, `target_schema`, `target_table`, `business_key_column` (array), `load_mode`, `max_drop_percent`, `min_row_count`, `handler_key`, `enabled` |
| `transformation_source_config` | One source table of a job | `alias`, `source_schema`, `source_table`, `role` (DRIVER/JOINED), `latest_mode`, `business_key_column`, `snapshot_column` |
| `transformation_join_config` | How two sources join | `join_ordinal` (order), `left_alias`, `right_alias`, `join_type` (INNER/LEFT) |
| `transformation_join_condition` | One `left = right` inside a join | `left_column`, `right_column`, `normalize`, `left_format`, `right_format` |
| `transformation_filter_config` | One WHERE rule on a source | `source_alias`, `source_column`, `operator`, `filter_values`, `case_insensitive` |
| `transformation_column_config` | One target column | `source_alias`, `source_column`, `target_column`, `transform`, `constant_value` |
| `transformation_dependency` | "Run job A after job B" | `job_code`, `depends_on_job_code` |
| `transformation_audit` | One run (status, counts) | `tran_id`, `status`, counts, `details` |
| `transformation_error` | One problem row of a run | `error_type`, `business_key`, `source_row` |

Allowed values:

- **load_mode**
  - `SYNC`: insert new, update changed, and set `is_active = false` on rows not seen this run. (Mappings use this.)
  - `UPSERT`: insert and update only; never deactivates.
  - `FULL_RELOAD`: delete everything, then load. (Simple masters use this.)
  - `HANDLER`: the engine only reads and checks the source; the handler writes the target.
- **latest_mode** (which source rows count)
  - `ALL_ROWS`: every row (masters in `aur_map_test`).
  - `COMPLETE_SNAPSHOT`: only rows of the latest `snapshot_column` date in the whole table (employee feed).
  - `PER_KEY_LATEST`: for each `business_key_column`, the row(s) with the latest `snapshot_column` (attribute feeds).
- **transform** (how a target column is filled)
  - `DIRECT` as is, `TRIM`, `NULLIF_EMPTY` (blank becomes NULL), `UPPER`, `LOWER`, `REMOVE_COMMAS`, `YES_NO`,
    `NOT_BLANK` (true/false), `SPLIT_ARRAY` ("A, B" becomes `{A,B}`)
  - `CONSTANT`: the value in `constant_value`
  - `FALLBACK`: this column, or when blank the column named in `constant_value`
  - `EVIDENCE`: mappings only, see section 7
- **operator** (filters): `EQ`, `NE`, `LIKE`, `IN`, `NOT_IN`, `IS_NULL`, `IS_NOT_NULL`, `IS_BLANK`, `IS_NOT_BLANK`
- **normalize** (join conditions): `NONE`, `TRIM`, `TRIM_UPPER`, `TRIM_LOWER`, `TEXT`, `LIST` (see section 7)

> **Your database has no default values** on `id`, `config_version` and `updated_at`.
> Every INSERT into a config table must write them. Copy the pattern from `demo/09_mapping_changes.sql`:
> `id = (SELECT COALESCE(MAX(id),0) FROM <table>) + row_number() OVER ()`, `config_version = 1`, `updated_at = CURRENT_TIMESTAMP`.

---

## 5. What happens in one run (JobRunner)

All steps run in **one transaction**. If any step fails, nothing is written.

| # | Step | In plain words |
|---|---|---|
| 1 | Lock | Only one run of the same job at a time. |
| 2 | Count | How many active rows the target has now (for the safety checks). |
| 3 | Check sources | The DRIVER must have data, otherwise the run stops (FEED_INCOMPLETE). |
| 4 | Duplicate keys | Keys with more than one different source row are reported (the first one is loaded). |
| 5 | Rejected rows | Rows with a blank business key are reported and skipped. |
| 6 | Clear | FULL_RELOAD only: delete the target rows. |
| 7 | Load | One `INSERT ... SELECT ... ON CONFLICT (business key) DO UPDATE`. It returns inserted / updated / unchanged / reactivated counts. |
| 8 | Safety checks | Stop and roll back if the run would load 0 rows into a non-empty table, fewer than `min_row_count`, or drop more than `max_drop_percent`. |
| 9 | Deactivate | SYNC only: rows this run did not touch get `is_active = false`, `deactivated_on = now`. |
| 10 | Handler | If the job has a `handler_key`, its Java handler runs now, in the same transaction. |

For `load_mode = HANDLER` only steps 1, 3, 4, 5 and 10 run.

---

## 6. Master jobs (example: EST_MASTER_LOAD)

A master job reads one or more sources and writes one row per business key.

EST_MASTER_LOAD in config:

- **Job:** target `est_master`, business key `{est_business_func_id}`, load_mode `FULL_RELOAD`.
- **Sources:**
  - `EMP_MAP` = `archer_or_employee_mapping_g` (DRIVER, COMPLETE_SNAPSHOT on `as_of_date`)
  - `EST_OWNER` = `est_business_owners_g` (JOINED, COMPLETE_SNAPSHOT)
  - `MSI_EST` = `msi_ref_est_details_g` (JOINED, COMPLETE_SNAPSHOT)
- **Filter:** `EMP_MAP.employee_status EQ A`
- **Columns:** `EST_OWNER.level_4_business_function_id -> est_business_func_id` (DIRECT),
  `EST_OWNER.level_4_business_function_name -> est_name` (TRIM), `MSI_EST.key -> est_key` (NULLIF_EMPTY), ...

### To add a new master
1. Create the target table, with `is_active`, `deactivated_on`, `last_updated_on`, `transformation_id`, and a
   UNIQUE constraint on the business key (the load's ON CONFLICT needs it).
2. Insert 1 row in `transformation_job_config` (`job_type = 'MASTER'`, `enabled = true`).
3. Insert the sources (exactly one DRIVER), the joins and join conditions, the filters, and one column row per target column.
4. Check it before it writes anything:
   - `GET /api/v2/transformations/jobs/{job}/logic` explains the job in English. Read it.
   - `GET .../sql` shows the SQL. Paste it in DBeaver if you want.
   - `POST .../dry-run` runs everything and rolls back. It returns the counts.
5. Then `POST .../run`.

No Java change.

---

## 7. Mapping jobs (EST to LE, Applications, Models, Third Parties, Risk)

A mapping job writes **pairs**, e.g. `(business_function_id, model_id)`, plus an `evidence` JSON.
All five are **config only**. Two generic features make that possible.

### 7.1 LIST joins: "one value or a list, it doesn't matter"
Use LIST **only when a column really holds lists or names**. It calls `match_keys` on every row, which is
slow on big tables (about 14x slower than a plain join in our test). When both sides hold one id each,
use `normalize = 'TRIM_UPPER'`: a plain `UPPER(TRIM(a)) = UPPER(TRIM(b))` join.

Set `normalize = 'LIST'` on a join condition. Then:

- Each side is read as a list. `"101"`, `"101, 102"` and `"101; 102"` all work.
- Each side can name **several columns**, comma-separated. Their values form one list.
  Example: `business_sme_emp_id, business_authorizing_svp_emp_id`.
- The rows match when the two lists **share any value**.
- `left_format` / `right_format` say what each side holds:

| Format | Example value | Compared on |
|---|---|---|
| `VALUE` (default) | `MCF`, `00123` | the value, upper-cased |
| `EMPLOYEE_ID` | `101; 102` | the id |
| `EMAIL` | `a@b.com` | the email, upper-cased |
| `FIRST_LAST` | `John A. Smith` | first + last name (middle name ignored) |
| `LAST_FIRST` | `Smith, John` (lists split on `;` only) | first + last name |
| `FIRST_ONLY` | `John` | first name |
| `LAST_ONLY` | `Smith` | last name |

If one side is `FIRST_ONLY`, both sides are compared on first name only (same for `LAST_ONLY`).
The DB function `aur_transformation.match_keys(value, format, match_on)` does the splitting and name cleaning.
You can call it yourself in DBeaver to see the keys: `SELECT aur_transformation.match_keys('Smith, John A.; Doe, Jane', 'LAST_FIRST', 'FULL');`

### 7.2 EVIDENCE column: "how many people are behind this pair"
A column row with `transform = 'EVIDENCE'`:

- `constant_value` = the fixed part of the JSON, e.g. `{"ruleCode": "EST_MODEL_OWNER_MAPPING", "relationshipPath": "EST -> Model Owner -> Model", "source": "rmg_model_inventory_g"}`
- `source_column` = what to count, e.g. `EMP.employee_id`
- The engine adds `"count"` = the number of **distinct** values behind each pair.
- With an EVIDENCE column, the job writes **one row per pair**, even when many employees link it.

### 7.3 The rule for every attribute source
Attribute feeds use `latest_mode = PER_KEY_LATEST` on `as_of_date`: the latest row per key (ties are all kept).
The employee feed uses `COMPLETE_SNAPSHOT`: all rows of the latest `as_of_date`, so an employee under several L4 ids keeps all of them.

### 7.4 Example: EST_MODEL_MAPPING

```
MODEL (model_master, DRIVER, active)
  -> RMG (rmg_model_inventory_g, latest per model_id)       MODEL.model_id = RMG.model_id
  -> EMP (archer employee feed, latest snapshot, status A)  RMG.model_owners (FIRST_ONLY) = EMP.employee_name (FIRST_LAST)
  -> EST (est_master, active)                               EMP.service_id = EST.est_service_id
writes (EST.est_business_func_id, MODEL.model_id), evidence count = distinct EMP.employee_id
```

The other four follow the same shape. See `demo/09_mapping_changes.sql` for their full config.

### 7.5 To add a new mapping type
1. Create the mapping table: the two pair columns, `evidence jsonb`, `transformation_id`, `is_active`,
   `deactivated_on`, `last_updated_on`, and a UNIQUE constraint on the pair.
2. Copy the config block of the closest existing mapping in `09_mapping_changes.sql` and change:
   - the job row (`job_type = 'MAPPING'`, `load_mode = 'SYNC'`, `business_key_column = '{pair_col_1,pair_col_2}'`)
   - the sources (master = DRIVER `ALL_ROWS`; attribute feeds `PER_KEY_LATEST`; employees `COMPLETE_SNAPSHOT`)
   - the joins and join conditions (`normalize = 'LIST'`, with the right formats)
   - the filters (active masters, `employee_status = A`)
   - three column rows: the two pair columns (DIRECT) and the evidence column (EVIDENCE)
   - the dependency rows (run after its masters)
3. `/logic`, `/dry-run`, then `/run`.
4. Copy the closest `demo/checks/check_*.sql` and change the tables and columns (section 10).

No Java change.

---

## 8. Auditable Entities

### 8.1 AE master (AE_MASTER_LOAD)
A plain config job, like any master (section 6). Two extras it uses:
- `inactive_status_column` / `inactive_status_value` on the job: SYNC deactivation also sets `ae_status = 'Inactive'`.
- `FALLBACK` columns: take a second column when the first is blank.

Script: `demo/05_auditable_entity_changes.sql`.

### 8.2 AE attributes (AE_ATTRIBUTE_LOAD, handler `ae_attribute`)
This one needs Java, because each tag type is resolved against a **different master**.
The job has `load_mode = HANDLER`. The engine reads the source with the job's filters and column rows; then
`AeAttributeHandler` does 5 SQL steps:

1. **Build tags** into a temp table. The M7 type name is translated with `ae_attribute_type_mapping`
   (e.g. `Direct Legal Entity` becomes `Legal Entity`). The custom columns and `label_names` become one
   **metadata JSON** (DB function `ae_attribute_metadata`).
2. **Resolve** each tag to its master, one UPDATE per row of `ae_attribute_resolution_config`:
   - `DIRECT`: `source_attr_id` = the master's id column (e.g. Legal Entity: `le_code`)
   - `NAME`: `attr_name` = the master's name column (e.g. Location: `location_name`, Regulations: `reg_name`)
   - `INDIRECT`: a custom column = the master's column (e.g. Applications: `custom_column_1` = `app_code`)
3. **Upsert** the tags on their natural key. A tag whose value is **not in its master** (UNMATCHED) or is
   **inactive there** (MASTER_INACTIVE) is written with `attr_status` = the job's `inactive_status_value`
   (default `Inactive`), so the UI shows it in amber and the user can remove it. `resolution_comment` says why.
   If the master gets the value later, the next run sets the status back to the source status.
4. **Inactivate** tags that are gone (limited by `max_drop_percent`).
5. **Report** tags that matched nothing (UNMATCHED), more than one row (AMBIGUOUS), or an unknown AE, as error rows.

The AE lookup table comes from config: it is the job's one JOINED source that has no join (`JobDefinition.referenceSource()`).

The job **must** have column rows for `ae_id, ae_internal_id, attr_type, source_attr_id, label_names, custom_column_1..5`.
If one is missing, the run stops with "Job AE_ATTRIBUTE_LOAD needs column config rows (target_column) for: ...".

**To add a new AE attribute type:** config only.
1. One row in `ae_attribute_type_mapping` (M7 name to mAP name).
2. One row in `ae_attribute_resolution_config` (method, source field, master table, master column).

Scripts: `demo/07_ae_attribute_changes.sql`, `demo/11_handler_tables_from_config.sql`.

### 8.3 LE parent/child (LE_PARENT_CHILD_MAPPING, handler `le_parent_child`)
`LegalEntityParentChildHandler` rebuilds `le_parent_child_mapping` (the job's target table) from the Archer legal
entities. The lookup master `legal_entity_master` is the job's source without a join. A child whose parent is
not found becomes an UNMATCHED error row. It runs after LEGAL_ENTITY_MASTER_LOAD. Script: `demo/11_handler_tables_from_config.sql`.

---

## 9. Writing a new handler (only if config really can't do it)

Ask first: can a new **generic** config feature do it, for every job? (That is how LIST and EVIDENCE were added.)
If not:

1. Create a class in `handler/` that implements `JobHandler`:
   - `key()` returns the handler key, e.g. `"my_rule"`.
   - `afterLoad(definition, tranId)` does the work with `NamedParameterJdbcTemplate` (same transaction) and
     returns a `HandlerResult` (a one-line summary plus any error rows).
2. Annotate it with `@Component`. `JobHandlerRegistry` finds it on its own.
3. Put every query in a new class `sql/MyRuleSql.java` (static methods that return the SQL text). The handler
   only calls those methods and runs the result with `jdbc`.
4. Take every table from `definition` (target, sources, `referenceSource()`), never from a string in Java.
5. Set `handler_key = 'my_rule'` on the job. Use `load_mode = 'HANDLER'` if the handler writes the target itself.
6. Keep methods short (20-30 lines), a javadoc on each, comments after the main lines.
7. Add a line to `TransformationLogicServiceV2` if the handler changes what the job does, so `/logic` stays true.

---

## 10. Testing a job

### Unit tests (`mvn test`, about 110 tests, no database needed)

| Test class | What it checks |
|---|---|
| `sql/SqlExpressionsTest` | every transform, filter operator, join normalize, match format |
| `sql/MappingSqlTest`, `sql/JobSqlTest` | the SQL of a mapping (LIST joins, formats, EVIDENCE, latest rows) and of a master |
| `sql/AeAttributeSqlTest`, `sql/LeParentChildSqlTest` | the handlers' SQL (inactive tags, DIRECT/NAME matching, edges) |
| `engine/JobRunnerTest` | the 10 steps for SYNC, FULL_RELOAD, UPSERT and HANDLER jobs, every safety check, lock, dry run |
| `handler/*Test` | the AE attribute and LE parent/child steps, and finding a handler by key |
| `service/*Test` | job, config, audit and logic services (batch order, skipped jobs, error rows) |
| `controller/TransformationControllerV2Test` | every endpoint and its HTTP status (400, 409, 422 for errors) |

`TestJobs` (test root) builds sample config rows; copy one of its jobs to test a new one.
The database and repositories are mocked with Mockito, so the tests check *which* SQL runs and *with what*.
The `demo/checks/` scripts below check the data on a real database.

### On a database

| Tool | What it tells you |
|---|---|
| `GET /jobs/{job}/logic` | The job in plain English, built from its config. The quickest way to spot a wrong config row. |
| `GET /jobs/{job}/sql` | The exact SQL. |
| `POST /jobs/{job}/dry-run` | Runs every step, then rolls back. Returns the counts and warnings. |
| `GET /runs/{tranId}` and `/runs/{tranId}/errors` | What a real run did, and its error rows. |
| The application log (INFO) | One line per step of every run: rows before, sources, duplicates, load counts, safety checks, deactivated, and each AE handler step. |
| `logging.level.com.ss.corp.map.trans.v2: DEBUG` | Also prints every SQL statement with its parameters, ready for DBeaver. |
| `demo/checks/check_*.sql` | **Independent check of a mapping table** (below). |

### Mapping check scripts (`demo/checks/`)

| Script | Checks |
|---|---|
| `check_est_le_mapping.sql` | `est_legal_entity_mapping` |
| `check_est_application_mapping.sql` | `est_application_mapping` |
| `check_est_model_mapping.sql` | `est_model_mapping` |
| `check_est_third_party_mapping.sql` | `est_third_party_mapping` |
| `check_risk_unit_risk_mapping.sql` | `risk_unit_risk_mapping` |

Each one rebuilds the expected pairs in **plain SQL**, with the same rules as the config but without the service,
and compares them with the mapping table. Run the whole file in DBeaver (Execute SQL Script, Alt+X):

1. Creates a temp view of the expected pairs, with the count and the employees (or risk instances) behind each pair.
2. Creates a temp view that puts the expected pairs next to every row of the mapping table.
3. Lists pairs for one EST and/or one target (set them in `p`; NULL = all). Problems come first.
4. Summary by result. **Correct = only `OK` and `OK (inactive)` rows.**

| Result | Meaning |
|---|---|
| `OK` | Expected, active, same count. |
| `OK (inactive)` | Not expected and inactive. Correct. |
| `MISSING` | Expected, but not in the table. |
| `INACTIVE` | Expected, but marked inactive. |
| `WRONG COUNT` | Expected and active, but `evidence.count` differs. |
| `EXTRA` | Active in the table, but the rules don't produce it. |

Problems right after a source refresh are normal: re-run the job, then re-run the check.
If you change a format or filter in config, change it in the check script too.

**Why totals differ by EST and by target:** one EST can link to many models and one model to many ESTs, and one
employee can link several pairs. Compare pair by pair (the check does that), not total counts.

---

## 11. Database scripts (`demo/`)

| Script | Run on your DB? | What it does |
|---|---|---|
| 01 to 04 | No (local demo) | Config tables, target tables and sample data for running locally. |
| 05 | Yes | AE_MASTER_LOAD as a config job. |
| 06 | No (local demo) | AE attribute sample data. |
| 07 | Yes | AE attribute config tables, rules and the metadata function. |
| 08 | Yes (once, if not done) | Mapping tables: `active_flag` becomes `is_active` + `deactivated_on`. |
| 09 | Yes | `match_keys` function, LIST/EVIDENCE constraints, mapping tables, config of the 5 mappings. Safe to re-run. |
| 10 | No (local demo) | Sample sources and masters for the mappings. |
| 11 | Yes, after 09 | Handlers take their tables from config; LE parent/child becomes its own job. |
| `checks/` | Yes, any time | Read-only check scripts (temp views only). |

Order on your DB: **05, 07, 08 (if not done), 09, 11**.

---

## 12. Common errors and what they mean

| Error | Cause | Fix |
|---|---|---|
| `null value in column "id"` / `"config_version"` | Your config tables have no defaults. | Write `id`, `config_version`, `updated_at` in the INSERT (section 4). |
| `column "is_active" does not exist` on a mapping table | The table still has `active_flag`. | Run the DO block in step 3 of `09` (it converts the table). |
| `src.<column> does not exist` | That target column has no row in `transformation_column_config`. The engine only selects configured columns. | Add the column row. |
| `needs column config rows (target_column) for: ...` | AE attributes is missing a required column row. | Run step 5 of `07`. |
| `FEED_INCOMPLETE ... produced 0 rows` | The joins found nothing, but the target has rows. The old data is kept. | Check the joins with `/logic` and the check script; usually a code or format mismatch in the source. |
| `VOLUME_CHANGE ... above max_drop_percent` | The run would remove too many rows. | Check the source. If the drop is real, raise `max_drop_percent` for one run. |
| `Driver source X is empty` | The DRIVER's latest snapshot has no rows. | Check the feed. |

---

## 13. Code rules for this project

- Keep it simple. No feature "for later".
- Methods of 20 to 30 lines at most, a javadoc on every method, a short comment after the main lines.
- Config first. A handler only when config can't say it.
- SQL lives only in the `sql` package. Every other class calls it.
- No table or schema name in Java or in a query string; take it from config.
- After any change: `mvn test`, start the app once (Hibernate validates the entities against the tables),
  then dry-run the jobs you touched.
