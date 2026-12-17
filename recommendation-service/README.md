# mAP Generic Recommendation Service

Recommends attributes for an Auditable Entity (AE) from the relationships the Transformation Service
prepares. One configuration-driven engine runs every rule: a rule is a row in
`aur_map_app.recommendation_rule_config`, not code. Java 21, Spring Boot 3.3, Spring Data JPA + JdbcTemplate,
PostgreSQL, Spring Cloud AWS SQS. Base package `com.ss.corp.map.recommendation`.

API contract: [`api/openapi.yml`](api/openapi.yml) (OpenAPI 3.0.3, lints clean).

| Mode | Endpoint | What it does |
|---|---|---|
| PREVIEW | `POST /api/v1/recommendations/generate` | Uses the attributes in the request. No database changes. |
| PERSIST | `POST /api/v1/recommendations/generate`, or an SQS message | Uses the AE's committed tags, saves the result, returns the stored PENDING ones. |
| STORED | `GET /api/v1/recommendations/aes/{aeId}` | Reads what the last PERSIST saved, without generating. |

## How a request runs

The REST controller and the SQS listener both call `RecommendationEngine`:

1. **ContextResolver** works out what the AE has. PREVIEW: the request's `attributes`. PERSIST: the AE's
   active tags in `auditable_entity_attributes`, read under a lock on the AE (404 if the AE doesn't exist).
2. **RuleRegistry** picks the enabled rules whose driver type the AE has (EST, RISK_UNIT, ...).
3. **GenericMappingExecutor** runs the same query for every rule, built from its config row: the active
   mapping rows for the driver ids, joined to the target's active master row for its name.
4. **RecommendationAggregator** combines candidates by (target type, target id), drops targets the AE
   already has, and merges the evidence (below).
5. **ReasonBuilder** writes the DETAILED reason when the mapping had evidence and the rule's detailed text
   can be filled from it, otherwise the GENERIC one.
6. **PersistenceManager** (PERSIST only) syncs `ae_attribute_recommendation`:

   | Scenario | Behaviour |
   |---|---|
   | New eligible recommendation | Insert as PENDING |
   | Eligible and PENDING (or SUPERSEDED earlier) | Refresh name, reason and evidence; PENDING |
   | REJECTED | Keep the rejection |
   | ACCEPTED | Keep the review decision |
   | PENDING, no longer eligible or now tagged | SUPERSEDED |
   | PREVIEW | No database changes |
   | STORED | Read only |
7. **ResponseMapper** groups by target type (screen order), each list sorted by name.

## Evidence and reasons

Each mapping table has the driver id, the target id and an `evidence` JSONB column (see the workbook tabs).
The response returns that evidence with the reason:

- **One driver** (one EST maps to the target): the row's evidence as stored, for example
  `{ "estId": "10001", "legalEntityCode": "2001", "employeeCount": 2, "employees": [...], ... }`.
- **Several drivers** (two ESTs map to the same Legal Entity): `estIds: [...]`, numbers added up
  (`employeeCount`), arrays joined without duplicates (`employees`, `relationships`), other values kept once
  (an array if the rows disagree).
- **Detailed text** comes from `detailed_reason_template`. It can use `{anyEvidenceKey}` (an array is
  joined with ", ") and `{targetName}`, `{targetType}`, `{driverType}`, `{driverIds}`. If the mapping row has
  no evidence, or a placeholder has no value, the generic `reason_template` is used.

## Rules (`src/main/resources/db/recommendation-rules.sql`)

| Rule | Driver -> Target | Mapping table | Status |
|---|---|---|---|
| `EST_LE_EMPLOYEE_MAPPING` | EST -> LEGAL_ENTITY | `est_legal_entity_mapping` (`est_id`, `le_code`) | From the workbook |
| `EST_APPLICATION_OWNER_MAPPING` | EST -> APPLICATION | `est_application_mapping` (`business_function_id`, `app_code`) | From the workbook |
| `EST_MODEL_OWNER_MAPPING` | EST -> MODEL | `est_model_mapping` (`business_function_id`, `model_id`) | From the workbook |
| `EST_TPRM_ENGAGEMENT_MANAGER` | EST -> THIRD_PARTY | `est_third_party_mapping` (`business_function_id`, `engagement_id`) | From the workbook |
| `RISK_UNIT_RISK_INSTANCE_MAPPING` | RISK_UNIT -> RISK | `risk_unit_risk_mapping` (`risk_unit_code`, `risk_code`) | From the workbook |

Adding a rule, or changing a mapping table, is one row in `recommendation_rule_config`. Table and column
names are checked against a strict pattern before they go into SQL, and the ids are bound as parameters.
The driver column is compared as text, so `bigint` (`est_id`) and text ids both work.

## Before running it

- **Check the guesses:** the master name columns (`legal_entity_master.le_name`,
  `application_master.app_name`, `model_master.model_name`, and the Third Party master keyed on `engagement_id` with
  `third_party_name`), and that `business_function_id` in the Application, Model and Third Party mappings holds the same value as the EST id tagged on the AE.
- **`ae_attribute_recommendation`:** `recommendation-schema.sql` has the shape the service expects. Line it
  up with the existing table (column names, unique key on `ae_id, attr_type, attr_id`).
- **Risk Unit tags:** RISK_UNIT is read from the AE's `archerRiskUnit` tags, and its id must equal `risk_unit_code`.
  Only the target (Risk) master is checked for active; the workbook's open question on inactive Risk Instances
  is left to the Transformation Service.
- **Mapping tables are large?** The driver column is compared as text, so for a `bigint` driver add an index
  on `(est_id::text)` (or `(business_function_id::text)`) if the plan shows a sequential scan.

## Configuration

| Property | Env var | Default |
|---|---|---|
| `spring.datasource.url` | `DB_URL` | `jdbc:postgresql://localhost:5432/map` |
| `map.recommendation.sqs.enabled` | `SQS_ENABLED` | `false` |
| `map.recommendation.sqs.queue` | `RECOMMENDATION_QUEUE` | `map-recommendation-requests` |

The SQS message is the same JSON as the generate request; it always runs as PERSIST. An unknown AE is
logged and dropped; other failures are rethrown so the queue retries and then dead-letters the message.

## Tests

`RecommendationApiIT` runs the service against PostgreSQL 16 with the Legal Entity, Application and Model tables
as the workbook specifies them (`bigint` EST ids, `active_flag`, `is_active`). It covers detailed and generic
reasons, evidence merged across two ESTs, inactive mappings and masters, already-tagged targets, the PERSIST
lifecycle (REJECTED kept, obsolete SUPERSEDED, re-run idempotent), STORED, 400 and 404.
Each test runs in a rolled-back transaction.

```
TEST_DB_URL=jdbc:postgresql://localhost:5432/map_test mvn test -Dtest='*IT'
```

Not tested: the SQS listener against a real queue.
