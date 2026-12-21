package com.ss.corp.map.trans.v2.handler;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import com.ss.corp.map.trans.v2.engine.JobSql;
import com.ss.corp.map.trans.v2.engine.Sql;
import com.ss.corp.map.trans.v2.engine.SqlStatement;
import com.ss.corp.map.trans.v2.entity.ColumnConfig;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.entity.Tables;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.exception.TransformationException.Type;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.RunResult.HandlerError;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * AE attributes (handler_key "ae_attribute", job AE_ATTRIBUTE_LOAD, load_mode HANDLER).
 * <p>
 * The engine has already read the source with the job's filters and column config (one row per business key).
 * This handler then does 5 steps, all in SQL, all in the run's transaction:
 * <ol>
 *   <li><b>Build tags</b>: copy those rows into a temp table, map the M7 attr_type to the mAP attr_type
 *       ({@value Tables#AE_ATTRIBUTE_TYPE_MAPPING}) and build metadata JSON from label_names + custom_column_1..5.</li>
 *   <li><b>Resolve</b>: for each enabled rule in {@value Tables#AE_ATTRIBUTE_RESOLUTION_CONFIG}, find the tag's
 *       row in its master table: 0 rows = UNMATCHED, 1 = RESOLVED (MASTER_INACTIVE if that row is inactive),
 *       more = AMBIGUOUS. ref_code is the master's business key.</li>
 *   <li><b>Upsert</b> into the target on its natural key (ae_id, ae_internal_id, attr_type, source_attr_id,
 *       metadata type). Only origin M7 rows are touched; version + 1 when something changed.
 *       A tag whose value is not in its master (UNMATCHED) or is inactive there (MASTER_INACTIVE) is written with
 *       attr_status = inactive_status_value, so the UI shows it in amber and the user can remove it. When the
 *       master gets the value later, the next run sets it back to the source status.</li>
 *   <li><b>Inactivate</b> M7 tags no longer in the source (attr_status = inactive_status_value,
 *       removed_from_source_on = now). Fails the run if that is more than max_drop_percent of them.</li>
 *   <li><b>Report</b> UNMATCHED / AMBIGUOUS tags, and tags whose auditable entity does not exist, as error rows.</li>
 * </ol>
 * The job's column config must provide: ae_id, ae_internal_id, attr_type, attr_name, attr_status, source_attr_id,
 * attr_desc, label_names and custom_column_1..5.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AeAttributeHandler implements JobHandler {

    static final String KEY = "ae_attribute";
    /** Target columns BUILD_TAGS reads from src: each needs a transformation_column_config row. */
    static final List<String> REQUIRED_COLUMNS = List.of("ae_id", "ae_internal_id", "attr_type", "source_attr_id",
            "label_names", "custom_column_1", "custom_column_2", "custom_column_3", "custom_column_4", "custom_column_5");
    private static final String TAGS = "\"ae_attribute_tags\"";      // temp table, dropped at commit/rollback
    private static final String MODIFIED_BY = "MAP_TRANSFORMATION";
    private static final String DEFAULT_INACTIVE_STATUS = "Inactive";
    private static final Set<String> METHODS = Set.of("DIRECT", "INDIRECT", "NAME");
    private static final int ERROR_LIMIT = 1000;

    /**
     * Step 1. {sourceRows} is the engine's WITH clause ending in {@code src}. One row per natural key.
     * metadata comes from the DB function ae_attribute_metadata (created by demo/07_ae_attribute_changes.sql).
     */
    private static final String BUILD_TAGS = """
            -- temp table, lives only for this run (dropped at commit or rollback)
            CREATE TEMP TABLE {tags} ON COMMIT DROP AS
            -- src = source rows after the job's filters and column config (built by the engine)
            {sourceRows}
            -- one tag per natural key (two raw types can map to the same mAP type)
            SELECT DISTINCT ON (src.ae_id, src.ae_internal_id, mapped.attr_type, src.source_attr_id,
                                COALESCE(meta.metadata ->> 'type', ''))
                row_number() OVER () AS tag_id,                  -- id used by the resolve step
                src.*,                                            -- every column from the column config
                mapped.attr_type AS canonical_type,               -- mAP attr_type, e.g. Legal Entity
                meta.metadata,                                    -- JSON built from label_names
                -- false when the AE is not in auditable_entity (FK would fail, tag is skipped and reported)
                EXISTS (SELECT 1 FROM {aeTable} ae
                        WHERE ae.ae_id = src.ae_id AND ae.ae_internal_id = src.ae_internal_id) AS ae_exists,
                -- the 4 columns below are filled by the resolve step
                NULL::varchar(20) AS match_method,
                NULL::varchar(255) AS ref_code,
                NULL::varchar(50) AS resolution_status,
                ('No enabled resolution rule for attribute type ' || mapped.attr_type)::varchar(1000) AS resolution_comment
            FROM src
            -- raw M7 attr_type to mAP attr_type; an unknown type is kept as it is
            CROSS JOIN LATERAL (
                SELECT COALESCE(
                    (SELECT tm.attr_type FROM {typeMapping} tm
                     WHERE LOWER(TRIM(tm.source_attr_type)) = LOWER(TRIM(src.attr_type)) LIMIT 1),
                    TRIM(src.attr_type)) AS attr_type
            ) mapped
            -- metadata JSON from label_names + custom_column_1..5 (DB function, see demo/07)
            CROSS JOIN LATERAL (
                SELECT {metadataFunction}(src.label_names, src.custom_column_1, src.custom_column_2,
                    src.custom_column_3, src.custom_column_4, src.custom_column_5) AS metadata
            ) meta
            -- same columns as DISTINCT ON; for a tie the first raw attr_type wins
            ORDER BY src.ae_id, src.ae_internal_id, mapped.attr_type, src.source_attr_id,
                     COALESCE(meta.metadata ->> 'type', ''), src.attr_type""";

    /** Step 2, once per rule: count the tag's candidates in the master table and set the resolution. */
    private static final String RESOLVE = """
            UPDATE {tags} t
            SET match_method = :method,                                   -- DIRECT, INDIRECT or NAME
                ref_code = CASE WHEN c.found = 1 THEN c.first_code END,  -- master key, only for exactly 1 match
                -- 0 matches, more than 1, 1 active, 1 inactive
                resolution_status = CASE WHEN c.found = 0 THEN 'UNMATCHED'
                                         WHEN c.found > 1 THEN 'AMBIGUOUS'
                                         WHEN c.active THEN 'RESOLVED'
                                         ELSE 'MASTER_INACTIVE' END,
                -- a short reason a person can read (NULL when RESOLVED)
                resolution_comment = CASE WHEN c.found = 0 THEN 'No ' || :master || ' row where ' || :masterColumn
                                                               || ' = ''' || COALESCE(c.value, '') || ''''
                                          WHEN c.found > 1 THEN c.found || ' ' || :master || ' rows match: '
                                                               || c.codes || CASE WHEN c.found > 3 THEN ', ...' ELSE '' END
                                          WHEN c.active THEN NULL
                                          ELSE c.first_code || ' is inactive in ' || :master END
            -- c = per tag, how many master rows match it
            FROM (
                SELECT g.tag_id,
                    MIN({value}) AS value,                        -- the value we looked up
                    COUNT(m.{key}) AS found,                      -- number of matching master rows
                    bool_or(m."is_active") AS active,             -- is the match active
                    MIN(m.{key}::text) AS first_code,             -- the master key when there is one match
                    -- first 3 codes ("[1 : 3]" has spaces so Spring does not read ":3" as a parameter)
                    array_to_string((array_agg(m.{key}::text ORDER BY m.{key}::text))[1 : 3], ', ') AS codes
                FROM {tags} g
                LEFT JOIN {masterTable} m ON {match}              -- LEFT JOIN keeps tags with 0 matches
                WHERE g.canonical_type = :attrType               -- only the tags of this rule
                GROUP BY g.tag_id
            ) c
            WHERE t.tag_id = c.tag_id""";

    /** Step 3. Insert new tags, update changed ones (origin M7 only), and count both. */
    private static final String UPSERT = """
            WITH written AS (
                -- new tags are inserted as origin M7
                INSERT INTO {target} AS a (ae_id, ae_internal_id, attr_type, attr_name, attr_status, source_attr_id,
                    attr_desc, metadata, ref_code, resolution_status, resolution_comment, match_method, origin,
                    transformation_id, modified_on, modified_by, removed_from_source_on)
                SELECT ae_id, ae_internal_id, canonical_type, attr_name,
                    -- not in the master (or inactive there): the tag is written inactive (amber in the UI)
                    CASE WHEN resolution_status IN ('UNMATCHED', 'MASTER_INACTIVE') THEN :inactive
                         ELSE attr_status END, source_attr_id,
                    attr_desc, metadata, ref_code, resolution_status, resolution_comment, match_method, 'M7',
                    :tid, (NOW() AT TIME ZONE 'UTC'), :by, NULL
                FROM {tags}
                WHERE ae_exists                                   -- skip tags of an unknown AE
                -- same natural key as the unique index uq_ae_attribute_natural_key_v5
                ON CONFLICT (ae_id, ae_internal_id, attr_type, source_attr_id, COALESCE(metadata ->> 'type', ''))
                -- existing tag: take the new values, clear removed_from_source_on, version + 1
                DO UPDATE SET attr_name = EXCLUDED.attr_name, attr_status = EXCLUDED.attr_status,
                    attr_desc = EXCLUDED.attr_desc, metadata = EXCLUDED.metadata, ref_code = EXCLUDED.ref_code,
                    resolution_status = EXCLUDED.resolution_status, resolution_comment = EXCLUDED.resolution_comment,
                    match_method = EXCLUDED.match_method, removed_from_source_on = NULL,
                    transformation_id = EXCLUDED.transformation_id, modified_on = EXCLUDED.modified_on,
                    modified_by = EXCLUDED.modified_by, version = a.version + 1
                WHERE a.origin = 'M7'                             -- never touch tags added in mAP
                  -- only when something changed, so version does not grow on every run
                  AND (a.attr_name, a.attr_status, a.attr_desc, a.metadata, a.ref_code, a.resolution_status,
                       a.resolution_comment, a.match_method, a.removed_from_source_on)
                      IS DISTINCT FROM (EXCLUDED.attr_name, EXCLUDED.attr_status, EXCLUDED.attr_desc, EXCLUDED.metadata,
                       EXCLUDED.ref_code, EXCLUDED.resolution_status, EXCLUDED.resolution_comment,
                       EXCLUDED.match_method, NULL::timestamp)
                RETURNING (xmax = 0) AS is_insert                 -- true = inserted, false = updated
            )
            -- unchanged tags are not in written, so the Java side works them out from tags
            SELECT COUNT(*) FILTER (WHERE is_insert) AS inserted,
                   COUNT(*) FILTER (WHERE NOT is_insert) AS updated,
                   (SELECT COUNT(*) FROM {tags} WHERE ae_exists) AS tags
            FROM written""";

    /** Step 4. An M7 tag in the target that is no longer in the source (same natural key). */
    private static final String REMOVED_FROM_SOURCE = """
            a.origin = 'M7' AND a.removed_from_source_on IS NULL  -- a current M7 tag
              -- that has no tag with the same natural key in this run
              AND NOT EXISTS (SELECT 1 FROM {tags} g
                              WHERE g.ae_exists AND g.ae_id = a.ae_id AND g.ae_internal_id = a.ae_internal_id
                                AND g.canonical_type = a.attr_type
                                AND g.source_attr_id IS NOT DISTINCT FROM a.source_attr_id
                                AND COALESCE(g.metadata ->> 'type', '') = COALESCE(a.metadata ->> 'type', ''))""";

    /** Step 5. Tags someone should look at. */
    private static final String PROBLEMS = """
            -- error type, readable key and reason for each tag a person should look at
            SELECT CASE WHEN NOT ae_exists THEN 'UNMATCHED_JOIN' ELSE resolution_status END AS error_type,
                concat_ws(' | ', ae_id, ae_internal_id, canonical_type, source_attr_id) AS business_key,
                CASE WHEN NOT ae_exists THEN 'Auditable entity ' || ae_id || ' / ' || ae_internal_id
                                             || ' is not in auditable_entity; tag skipped'
                     ELSE resolution_comment END AS detail
            FROM {tags}
            WHERE NOT ae_exists OR resolution_status IN ('UNMATCHED', 'AMBIGUOUS')
            ORDER BY 2
            LIMIT {limit}""";

    private final NamedParameterJdbcTemplate jdbc;
    private final JobSql jobSql;

    @Override
    public String key() {
        return KEY;
    }

    /** Runs the 5 steps (see the class comment) and returns the counts and the tags to report. */
    @Override
    public HandlerResult afterLoad(JobDefinition definition, String tranId) {
        JobConfig job = definition.job();
        // 0. Stop with a clear message if a column the handler reads has no column config row
        requireColumns(definition);
        // 1. Copy the source rows into a temp table of tags, with the mAP attr_type and the metadata JSON
        int tags = buildTags(definition);
        log.info("Job {} | AE 1. built {} tags from the source", job.getJobCode(), tags);
        // 2. For each attribute type rule, look every tag up in its master table (RESOLVED, UNMATCHED, ...)
        for (Rule rule : rules(definition)) {
            int resolved = resolve(rule);
            log.info("Job {} | AE 2. {} tags of '{}' checked against {}.{} ({})", job.getJobCode(), resolved,
                    rule.attrType(), rule.masterTable(), rule.masterColumn(), rule.method());
        }
        // 3. Insert new tags and update changed ones; tags not in the master are written inactive
        Map<String, Object> written = upsert(job, tranId);
        int inserted = count(written, "inserted");
        int updated = count(written, "updated");
        // Tags written but with nothing changed
        int unchanged = count(written, "tags") - inserted - updated;
        log.info("Job {} | AE 3. upsert: inserted={}, updated={}, unchanged={}", job.getJobCode(), inserted, updated, unchanged);
        // 4. Tags that are no longer in the source: set inactive (never deleted)
        int removed = inactivateRemovedTags(job, tranId);
        log.info("Job {} | AE 4. {} tags no longer in the source set inactive", job.getJobCode(), removed);
        // 5. UNMATCHED, AMBIGUOUS and unknown-AE tags become error rows for someone to review
        List<HandlerError> problems = problems();
        String summary = summary(job);
        log.info("Job {} | AE 5. {} tags to review; {}", job.getJobCode(), problems.size(), summary);
        return new HandlerResult(summary, problems, inserted, updated, unchanged, removed);
    }

    // ---------------------------------------------------------------------------------
    // Step 1: build the tags
    // ---------------------------------------------------------------------------------

    /**
     * src only has the columns in the job's column config (by target_column), so every column BUILD_TAGS reads
     * must be configured. Fails with a clear message instead of "column src.label_names does not exist".
     */
    private static void requireColumns(JobDefinition definition) {
        List<String> configured = definition.columns().stream().map(ColumnConfig::getTargetColumn).toList();
        List<String> missing = REQUIRED_COLUMNS.stream().filter(column -> !configured.contains(column)).toList();
        if (!missing.isEmpty()) {
            throw TransformationException.config("Job " + definition.jobCode() + " needs column config rows"
                    + " (target_column) for: " + String.join(", ", missing));
        }
    }

    /** Creates the temp table of tags from the engine's source rows. Returns how many tags. */
    private int buildTags(JobDefinition definition) {
        SqlStatement source = jobSql.sourceRows(definition);         // the engine's filtered source rows
        String sql = Sql.fill(BUILD_TAGS,
                "tags", TAGS,
                "sourceRows", source.sql(),
                "aeTable", lookupTable(definition),
                "typeMapping", Sql.table(Tables.SCHEMA, Tables.AE_ATTRIBUTE_TYPE_MAPPING),
                "metadataFunction", Sql.table(Tables.SCHEMA, Tables.AE_ATTRIBUTE_METADATA_FUNCTION));
        logSql("AE 1. build tags", sql, source.params());
        return jdbc.update(sql, source.params());                    // params = the filter values
    }

    // ---------------------------------------------------------------------------------
    // Step 2: resolve against the master tables
    // ---------------------------------------------------------------------------------

    /**
     * One row of ae_attribute_resolution_config, plus where its master table lives and what its key is
     * (both taken from the master's own job in transformation_job_config).
     */
    record Rule(String attrType, String method, String sourceField, String masterTable, String masterColumn,
            String masterSchema, String masterKey) {
    }

    /** The enabled rules, each checked and completed with its master job's schema and business key. */
    private List<Rule> rules(JobDefinition definition) {
        String sql = "SELECT attr_type, method, source_field, master_table, master_column FROM "
                + Sql.table(Tables.SCHEMA, Tables.AE_ATTRIBUTE_RESOLUTION_CONFIG) + " WHERE enabled ORDER BY id";
        return jdbc.query(sql, Map.of(), (row, i) -> rule(definition,
                row.getString("attr_type"), row.getString("method").trim().toUpperCase(),
                row.getString("source_field").trim(), row.getString("master_table").trim(),
                row.getString("master_column").trim()));
    }

    /** Checks one rule and finds its master job. Any problem is a config error that stops the run. */
    private Rule rule(JobDefinition definition, String attrType, String method, String sourceField,
            String masterTable, String masterColumn) {
        String where = "Resolution rule for '" + attrType + "': ";
        if (!METHODS.contains(method)) {                             // DIRECT, INDIRECT or NAME
            throw TransformationException.config(where + "method must be one of " + METHODS + ", not " + method);
        }
        boolean knownField = definition.columns().stream().map(ColumnConfig::getTargetColumn).anyMatch(sourceField::equals);
        if (!knownField) {                                           // source_field must be a column of the tags
            throw TransformationException.config(where + "source_field " + sourceField
                    + " is not a target_column in the column config of " + definition.jobCode());
        }
        // the master's own job says where the master table lives and what its key (ref_code) is
        List<Map<String, Object>> jobs = jdbc.queryForList("SELECT target_schema, business_key_column[1] AS key_column,"
                + " cardinality(business_key_column) AS key_parts FROM " + Sql.table(Tables.SCHEMA, Tables.JOB_CONFIG)
                + " WHERE job_type = 'MASTER' AND target_table = :table", Map.of("table", masterTable));
        if (jobs.size() != 1 || count(jobs.getFirst(), "key_parts") != 1) { // must be one job, one key column
            throw TransformationException.config(where + "master_table " + masterTable
                    + " must be the target of exactly one MASTER job with a one-column business key");
        }
        return new Rule(attrType, method, sourceField, masterTable, masterColumn,
                (String) jobs.getFirst().get("target_schema"), (String) jobs.getFirst().get("key_column"));
    }

    /**
     * Sets match_method, ref_code, resolution_status and resolution_comment on every tag of the rule's attr_type.
     * Returns how many tags it checked.
     */
    private int resolve(Rule rule) {
        String sql = Sql.fill(RESOLVE,
                "tags", TAGS,
                "masterTable", Sql.table(rule.masterSchema(), rule.masterTable()),
                "key", Sql.quote(rule.masterKey()),                  // becomes ref_code
                "value", tagValue(rule),                             // what the tag looks up
                "match", masterValue(rule) + " = " + tagValue(rule)); // the join condition
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("method", rule.method())
                .addValue("attrType", rule.attrType())
                .addValue("master", rule.masterTable())
                .addValue("masterColumn", rule.masterColumn());
        logSql("AE 2. resolve " + rule.attrType(), sql, params.getValues());
        return jdbc.update(sql, params);
    }

    /**
     * The tag's value to look up. DIRECT / INDIRECT: trimmed, without {}, quotes and commas (M7 sometimes sends
     * "{123}"). NAME: trimmed and lower case.
     */
    private static String tagValue(Rule rule) {
        String field = "g." + Sql.quote(rule.sourceField()) + "::text";
        return "NAME".equals(rule.method())
                ? "LOWER(TRIM(" + field + "))"
                : "TRIM(regexp_replace(" + field + ", '[{}\"'',]', '', 'g'))";
    }

    /** The master column, normalized the same way as the tag value (NAME = lower case). */
    private static String masterValue(Rule rule) {
        String column = "m." + Sql.quote(rule.masterColumn()) + "::text";
        return "NAME".equals(rule.method()) ? "LOWER(TRIM(" + column + "))" : "TRIM(" + column + ")";
    }

    // ---------------------------------------------------------------------------------
    // Steps 3-5: write, inactivate, report
    // ---------------------------------------------------------------------------------

    /** Step 3. Returns inserted, updated and tags (all tags that could be written). */
    private Map<String, Object> upsert(JobConfig job, String tranId) {
        String sql = Sql.fill(UPSERT, "tags", TAGS, "target", target(job));
        Map<String, Object> params = Map.of("tid", tranId, "by", MODIFIED_BY, "inactive", inactiveStatus(job));
        logSql("AE 3. upsert", sql, params);
        return jdbc.queryForMap(sql, params);
    }

    /** Step 4. Checks max_drop_percent first, then marks the removed tags inactive. Returns how many. */
    private int inactivateRemovedTags(JobConfig job, String tranId) {
        String removed = Sql.fill(REMOVED_FROM_SOURCE, "tags", TAGS);
        // first count: how many current M7 tags would go, out of how many
        Map<String, Object> counts = jdbc.queryForMap("SELECT COUNT(*) FILTER (WHERE " + removed + ") AS removed,"
                + " COUNT(*) FILTER (WHERE a.origin = 'M7' AND a.removed_from_source_on IS NULL) AS current"
                + " FROM " + target(job) + " a", Map.of());
        checkDropLimit(job, count(counts, "removed"), count(counts, "current")); // too many = run fails
        // then mark them inactive (never deleted)
        String sql = "UPDATE " + target(job) + " a SET attr_status = :inactive,"
                + " removed_from_source_on = (NOW() AT TIME ZONE 'UTC'), modified_on = (NOW() AT TIME ZONE 'UTC'),"
                + " modified_by = :by, transformation_id = :tid, version = a.version + 1 WHERE " + removed;
        Map<String, Object> params = Map.of("inactive", inactiveStatus(job), "by", MODIFIED_BY, "tid", tranId);
        logSql("AE 4. inactivate removed tags", sql, params);
        return jdbc.update(sql, params);
    }

    /** Fails the run (everything rolls back) when more than max_drop_percent of the current M7 tags would go. */
    static void checkDropLimit(JobConfig job, int removed, int current) {
        BigDecimal limit = job.getMaxDropPercent();
        if (limit == null || current == 0 || removed == 0) {
            return;
        }
        BigDecimal percent = BigDecimal.valueOf(removed * 100L).divide(BigDecimal.valueOf(current), 2, RoundingMode.HALF_UP);
        if (percent.compareTo(limit) > 0) {
            throw new TransformationException(Type.VOLUME_CHANGE, "Job " + job.getJobCode() + " would inactivate "
                    + removed + " of " + current + " attribute tags (" + percent + "%), above max_drop_percent " + limit);
        }
    }

    /** Step 5. UNMATCHED / AMBIGUOUS tags and tags of an unknown auditable entity, as error rows. */
    private List<HandlerError> problems() {
        String sql = Sql.fill(PROBLEMS, "tags", TAGS, "limit", String.valueOf(ERROR_LIMIT));
        logSql("AE 5. tags to review", sql, Map.of());
        return jdbc.query(sql, Map.of(), (row, i) -> new HandlerError(row.getString("error_type"),
                row.getString("business_key"), row.getString("detail")));
    }

    /**
     * One line for the run's warnings, e.g. "tags=120, RESOLVED=100, UNMATCHED=15, ..., written inactive=17".
     * written inactive = UNMATCHED + MASTER_INACTIVE tags of a known AE (attr_status set to inactive).
     */
    private String summary(JobConfig job) {
        Map<String, Object> c = jdbc.queryForMap("SELECT COUNT(*) AS total,"
                + " COUNT(*) FILTER (WHERE resolution_status = 'RESOLVED') AS resolved,"
                + " COUNT(*) FILTER (WHERE resolution_status = 'UNMATCHED') AS unmatched,"
                + " COUNT(*) FILTER (WHERE resolution_status = 'AMBIGUOUS') AS ambiguous,"
                + " COUNT(*) FILTER (WHERE resolution_status = 'MASTER_INACTIVE') AS inactive,"
                + " COUNT(*) FILTER (WHERE match_method IS NULL) AS no_rule,"
                + " COUNT(*) FILTER (WHERE NOT ae_exists) AS unknown_ae,"
                + " COUNT(*) FILTER (WHERE ae_exists AND resolution_status IN ('UNMATCHED', 'MASTER_INACTIVE'))"
                + " AS written_inactive FROM " + TAGS, Map.of());
        return "tags=" + c.get("total") + ", RESOLVED=" + c.get("resolved") + ", UNMATCHED=" + c.get("unmatched")
                + ", AMBIGUOUS=" + c.get("ambiguous") + ", MASTER_INACTIVE=" + c.get("inactive")
                + ", no rule=" + c.get("no_rule") + ", unknown AE=" + c.get("unknown_ae")
                + ", written " + inactiveStatus(job) + "=" + c.get("written_inactive");
    }

    // ---------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------

    /** The AE table (FK parent), from the job's source config: its JOINED source without a join. */
    private static String lookupTable(JobDefinition definition) {
        SourceConfig ae = definition.referenceSource();
        return Sql.table(ae.getSourceSchema(), ae.getSourceTable());
    }

    /** "schema"."table" of the job's target (auditable_entity_attributes). */
    private static String target(JobConfig job) {
        return Sql.table(job.getTargetSchema(), job.getTargetTable());
    }

    /** The attr_status for a removed tag: the job's inactive_status_value, or "Inactive". */
    private static String inactiveStatus(JobConfig job) {
        String value = job.getInactiveStatusValue();
        return value == null || value.isBlank() ? DEFAULT_INACTIVE_STATUS : value.trim();
    }

    /** Logs a statement at DEBUG with its parameters, ready to paste into DBeaver. */
    private static void logSql(String step, String sql, Map<String, ?> params) {
        if (log.isDebugEnabled()) {
            log.debug("{} SQL:\n{}\nparameters: {}", step, sql, params);
        }
    }

    /** Reads a count column as int (null = 0). */
    private static int count(Map<String, Object> row, String column) {
        return row.get(column) instanceof Number number ? number.intValue() : 0;
    }
}
