package com.ss.corp.map.trans.v2.handler;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import com.ss.corp.map.trans.v2.sql.AeAttributeSql;
import com.ss.corp.map.trans.v2.sql.JobSql;
import com.ss.corp.map.trans.v2.sql.Sql;
import com.ss.corp.map.trans.v2.sql.SqlStatement;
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
    private static final String MODIFIED_BY = "MAP_TRANSFORMATION";
    private static final String DEFAULT_INACTIVE_STATUS = "Inactive";
    private static final Set<String> METHODS = Set.of("DIRECT", "INDIRECT", "NAME");
    private static final int ERROR_LIMIT = 1000;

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
        // The engine's filtered source rows, as a WITH clause ending in src
        SqlStatement source = jobSql.sourceRows(definition);
        // Copy them into the temp table of tags
        String sql = AeAttributeSql.buildTags(source.sql(), lookupTable(definition));
        logSql("AE 1. build tags", sql, source.params());
        int tags = jdbc.update(sql, source.params());                // params = the filter values
        // Give Postgres row stats for the temp table, so the next joins don't run as nested loops
        jdbc.update(AeAttributeSql.analyzeTags(), Map.of());
        return tags;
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
        return jdbc.query(AeAttributeSql.rules(), Map.of(), (row, i) -> rule(definition,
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
        List<Map<String, Object>> jobs = jdbc.queryForList(AeAttributeSql.masterJob(), Map.of("table", masterTable));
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
        String sql = AeAttributeSql.resolve(Sql.table(rule.masterSchema(), rule.masterTable()), rule.masterKey(),
                rule.method(), rule.sourceField(), rule.masterColumn());
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("method", rule.method())
                .addValue("attrType", rule.attrType())
                .addValue("master", rule.masterTable())
                .addValue("masterColumn", rule.masterColumn());
        logSql("AE 2. resolve " + rule.attrType(), sql, params.getValues());
        return jdbc.update(sql, params);
    }

    // ---------------------------------------------------------------------------------
    // Steps 3-5: write, inactivate, report
    // ---------------------------------------------------------------------------------

    /** Step 3. Returns inserted, updated and tags (all tags that could be written). */
    private Map<String, Object> upsert(JobConfig job, String tranId) {
        String sql = AeAttributeSql.upsert(target(job));
        Map<String, Object> params = Map.of("tid", tranId, "by", MODIFIED_BY, "inactive", inactiveStatus(job));
        logSql("AE 3. upsert", sql, params);
        return jdbc.queryForMap(sql, params);
    }

    /** Step 4. Checks max_drop_percent first, then marks the removed tags inactive. Returns how many. */
    private int inactivateRemovedTags(JobConfig job, String tranId) {
        // First count: how many current M7 tags would go, out of how many
        Map<String, Object> counts = jdbc.queryForMap(AeAttributeSql.countRemoved(target(job)), Map.of());
        checkDropLimit(job, count(counts, "removed"), count(counts, "current")); // too many = run fails
        // Then mark them inactive (never deleted)
        String sql = AeAttributeSql.inactivateRemoved(target(job));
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
        String sql = AeAttributeSql.problems(ERROR_LIMIT);
        logSql("AE 5. tags to review", sql, Map.of());
        return jdbc.query(sql, Map.of(), (row, i) -> new HandlerError(row.getString("error_type"),
                row.getString("business_key"), row.getString("detail")));
    }

    /**
     * One line for the run's warnings, e.g. "tags=120, RESOLVED=100, UNMATCHED=15, ..., written inactive=17".
     * written inactive = UNMATCHED + MASTER_INACTIVE tags of a known AE (attr_status set to inactive).
     */
    private String summary(JobConfig job) {
        Map<String, Object> c = jdbc.queryForMap(AeAttributeSql.summary(), Map.of());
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
