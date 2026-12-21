package com.ss.corp.map.trans.v2.sql;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.model.JobDefinition;

/**
 * Every SQL statement a job needs, built from its config. It never runs SQL; {@link JobRunner} does.
 * Templates use {name} placeholders filled by {@link Sql#fill}.
 */
@Component
public class JobSql {

    /** Parameter holding the run id. Every row the load writes is stamped with it. */
    public static final String TRAN_ID_PARAM = "transformationId";
    /** Transaction-level advisory lock on one job: true when this run got it, false when the job is already running. */
    public static final String LOCK_SQL = "SELECT pg_try_advisory_xact_lock(hashtext(:lockKey))";
    static final int DUPLICATE_SAMPLE_LIMIT = 20;
    static final int REJECTED_SAMPLE_LIMIT = 1000;

    /** The load statement. prev = target before; loaded = rows written; the final SELECT counts them. */
    private static final String LOAD_TEMPLATE = """
            WITH {sources},
            {src},
            prev AS (
                SELECT {keyAliases}, {dataRow} AS old_row, {active} AS was_active
                FROM {target}
            ),
            loaded AS (
                INSERT INTO {target} ({insertColumns})
                SELECT {values}
                FROM src s
                WHERE TRUE
            {onConflict}    RETURNING (xmax = 0) AS is_insert, {keyAliases}, {dataRow} AS new_row
            )
            SELECT
                COUNT(*) FILTER (WHERE l.is_insert) AS inserted_count,
                COUNT(*) FILTER (WHERE NOT l.is_insert AND (p.old_row IS DISTINCT FROM l.new_row OR p.was_active IS NOT TRUE)) AS updated_count,
                COUNT(*) FILTER (WHERE NOT l.is_insert AND p.old_row IS NOT DISTINCT FROM l.new_row AND p.was_active IS TRUE) AS unchanged_count,
                COUNT(*) FILTER (WHERE NOT l.is_insert AND p.was_active IS FALSE) AS reactivated_count
            FROM loaded l
            LEFT JOIN prev p ON {keyJoin}""";

    /** Preview: the rows the load would write, one per business key. Touches no data. */
    public SqlStatement preview(JobDefinition definition) {
        SqlParts parts = SqlPartsBuilder.build(definition);
        String sql = Sql.fill("""
                WITH {sources},
                {src}
                SELECT * FROM src""",
                "sources", parts.sourceCtes(),
                "src", firstRowPerKey(parts));
        return new SqlStatement(sql, parts.params());
    }

    /**
     * For load_mode HANDLER: the WITH clause that defines {@code src}, the source rows after filters and column
     * config (one row per business key, columns named by target_column). A handler appends its own SELECT to it.
     */
    public SqlStatement sourceRows(JobDefinition definition) {
        SqlParts parts = SqlPartsBuilder.build(definition);
        String sql = Sql.fill("""
                WITH {sources},
                {src}
                """,
                "sources", parts.sourceCtes(),
                "src", firstRowPerKey(parts));
        return new SqlStatement(sql, parts.params());
    }

    /**
     * The load: one INSERT ... SELECT that writes every row and returns its own counts.
     * {@code prev} is the target before the statement; comparing it with {@code loaded} gives
     * inserted / updated / unchanged / reactivated. FULL_RELOAD has no ON CONFLICT (the target was emptied first).
     */
    public SqlStatement load(JobDefinition definition) {
        JobConfig job = definition.job();
        // Turn the config into SQL pieces: source CTEs, joins, column expressions, keys
        SqlParts parts = SqlPartsBuilder.build(definition);
        // The key columns (ON CONFLICT) and the data columns (INSERT list and change detection)
        List<String> keys = parts.keyColumns().stream().map(Sql::quote).toList();
        List<String> dataColumns = parts.columns().keySet().stream().map(Sql::quote).toList();
        List<String> insertColumns = insertColumns(job, dataColumns);
        String dataRow = "ROW(" + String.join(", ", dataColumns) + ")";
        // FULL_RELOAD emptied the target first, so it needs no ON CONFLICT
        boolean upsert = !"FULL_RELOAD".equals(job.getLoadMode());

        // Put the pieces into the load template; src = exactly one row per business key
        String sql = Sql.fill(LOAD_TEMPLATE,
                "sources", parts.sourceCtes(),
                "src", firstRowPerKey(parts),
                "keyAliases", keyAliases(keys),
                "dataRow", dataRow,
                "active", Sql.quote(activeColumn(job)),
                "target", targetTable(job),
                "insertColumns", String.join(", ", insertColumns),
                "values", String.join(", ", insertValues(dataColumns)),
                "onConflict", upsert ? onConflict(keys, insertColumns) : "",
                "keyJoin", keyJoin(keys.size()));
        return new SqlStatement(sql, parts.params());
    }

    /** Keys whose top-ranked source rows differ. The load keeps the first row; these keys are reported. */
    public SqlStatement duplicateKeys(JobDefinition definition) {
        SqlParts parts = SqlPartsBuilder.build(definition);
        List<String> mapped = new ArrayList<>();
        parts.columns().forEach((target, expression) -> {
            if (!parts.evidenceColumns().contains(target)) { // evidence is an aggregate, not a row value
                mapped.add(expression + " AS c" + mapped.size());
            }
        });
        List<String> rankOrder = parts.orderBy().subList(parts.keyExprs().size(), parts.orderBy().size());
        String sql = Sql.fill("""
                WITH {sources},
                cand AS (
                    SELECT {keyText} AS dup_key, {mapped},
                        RANK() OVER (PARTITION BY {keys}{rankOrder}) AS rnk
                    FROM {relation}
                    WHERE {loadable}
                ),
                dups AS (
                    SELECT dup_key FROM (SELECT DISTINCT * FROM cand WHERE rnk = 1) d
                    GROUP BY dup_key HAVING COUNT(*) > 1
                )
                SELECT dup_key::text AS dup_key, COUNT(*) OVER () AS total
                FROM dups ORDER BY 1 LIMIT {limit}""",
                "sources", parts.sourceCtes(), "keyText", parts.keyText(), "mapped", String.join(", ", mapped),
                "keys", parts.keyList(), "relation", parts.relation(), "loadable", parts.loadableCondition(),
                "rankOrder", rankOrder.isEmpty() ? "" : " ORDER BY " + String.join(", ", rankOrder),
                "limit", String.valueOf(DUPLICATE_SAMPLE_LIMIT));
        return new SqlStatement(sql, parts.params());
    }

    /** Source rows that pass the DRIVER filters but have a blank business key. */
    public SqlStatement rejectedRows(JobDefinition definition) {
        SqlParts parts = SqlPartsBuilder.build(definition);
        List<String> where = new ArrayList<>();
        where.add("NOT (" + parts.keyNotBlank() + ")");
        where.addAll(parts.driverFilters());
        String sql = Sql.fill("""
                WITH {sources}
                SELECT ({keyText})::text AS business_key,
                    to_jsonb(s)::text AS source_row,
                    COUNT(*) OVER () AS total
                FROM {relation}
                WHERE {where}
                LIMIT {limit}""",
                "sources", parts.sourceCtes(), "keyText", parts.keyText(), "relation", parts.relation(),
                "where", String.join("\n  AND ", where), "limit", String.valueOf(REJECTED_SAMPLE_LIMIT));
        return new SqlStatement(sql, parts.params());
    }

    /** Number of active rows in the target (baseline for the safety checks). */
    public SqlStatement activeRowCount(JobConfig job) {
        String sql = "SELECT COUNT(*) FROM " + targetTable(job) + " WHERE " + Sql.quote(activeColumn(job));
        return new SqlStatement(sql, Map.of());
    }

    /** MAX(snapshot_column) of one source. NULL means the source is empty. */
    public SqlStatement latestSnapshot(SourceConfig source) {
        String sql = "SELECT MAX(t." + Sql.quote(source.getSnapshotColumn()) + ")::text FROM "
                + Sql.table(source.getSourceSchema(), source.getSourceTable()) + " t";
        return new SqlStatement(sql, Map.of());
    }

    /**
     * SYNC: set inactive every active row this run did not write. Rows are never deleted.
     * When the job has inactive_status_column, that column is set to inactive_status_value too (e.g. ae_status).
     */
    public SqlStatement deactivateMissingRows(JobConfig job, String tranId) {
        Map<String, Object> params = new HashMap<>(Map.of(TRAN_ID_PARAM, tranId));
        String status = "";
        if (job.getInactiveStatusColumn() != null && !job.getInactiveStatusColumn().isBlank()) {
            status = ", " + Sql.quote(job.getInactiveStatusColumn().trim()) + " = :inactiveStatus";
            params.put("inactiveStatus", job.getInactiveStatusValue());
        }
        String sql = Sql.fill("""
                UPDATE {target} SET {active} = FALSE, "deactivated_on" = (NOW() AT TIME ZONE 'UTC'){status}
                WHERE {active} AND "transformation_id" IS DISTINCT FROM :{param}""",
                "target", targetTable(job), "active", Sql.quote(activeColumn(job)), "status", status,
                "param", TRAN_ID_PARAM);
        return new SqlStatement(sql, params);
    }

    /** FULL_RELOAD: empty the target first. DELETE, not TRUNCATE, because other tables reference masters by FK. */
    public SqlStatement clearTarget(JobConfig job) {
        return new SqlStatement("DELETE FROM " + targetTable(job), Map.of());
    }

    /** Every target (master and mapping) marks current rows with is_active; deactivated_on says when it went false. */
    static String activeColumn(JobConfig job) {
        return "is_active";
    }

    // ---------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------

    /** {@code src}: exactly one row per business key (the first by key, then latest_row_order). */
    private static String firstRowPerKey(SqlParts parts) {
        if (!parts.evidenceColumns().isEmpty()) {
            return groupedPerKey(parts);
        }
        List<String> select = new ArrayList<>();
        parts.columns().forEach((target, expression) -> select.add(expression + " AS " + Sql.quote(target)));
        return Sql.fill("""
                src AS (
                    SELECT DISTINCT ON ({keys}) {select}
                    FROM {relation}
                    WHERE {loadable}
                    ORDER BY {orderBy}
                )""",
                "keys", parts.keyList(), "select", String.join(", ", select), "relation", parts.relation(),
                "loadable", parts.loadableCondition(), "orderBy", String.join(", ", parts.orderBy()));
    }

    /**
     * {@code src} for jobs with an EVIDENCE column (mappings): GROUP BY the business key, so the evidence can count
     * the rows behind each pair. Other non-key columns take the value of the first row, as without evidence.
     */
    private static String groupedPerKey(SqlParts parts) {
        List<String> rankOrder = parts.orderBy().subList(parts.keyExprs().size(), parts.orderBy().size());
        String order = rankOrder.isEmpty() ? "" : " ORDER BY " + String.join(", ", rankOrder);
        List<String> select = new ArrayList<>();
        parts.columns().forEach((target, expression) -> {
            boolean plain = parts.keyColumns().contains(target) || parts.evidenceColumns().contains(target);
            String value = plain ? expression : "(array_agg(" + expression + order + "))[1]";
            select.add(value + " AS " + Sql.quote(target));
        });
        return Sql.fill("""
                src AS (
                    SELECT {select}
                    FROM {relation}
                    WHERE {loadable}
                    GROUP BY {keys}
                )""",
                "select", String.join(", ", select), "relation", parts.relation(),
                "loadable", parts.loadableCondition(), "keys", parts.keyList());
    }

    /** Data columns plus the 4 columns the engine manages. */
    private static List<String> insertColumns(JobConfig job, List<String> dataColumns) {
        List<String> columns = new ArrayList<>(dataColumns);
        columns.addAll(List.of("\"last_updated_on\"", "\"transformation_id\"", Sql.quote(activeColumn(job)),
                "\"deactivated_on\""));
        return columns;
    }

    /** Values for {@link #insertColumns}: the data from {@code src}, then now, the run id, active, not deactivated. */
    private static List<String> insertValues(List<String> dataColumns) {
        List<String> values = new ArrayList<>(dataColumns.stream().map(column -> "s." + column).toList());
        values.addAll(List.of("(NOW() AT TIME ZONE 'UTC')", ":" + TRAN_ID_PARAM, "TRUE", "NULL"));
        return values;
    }

    /** ON CONFLICT (keys) DO UPDATE SET every non-key column = EXCLUDED value. */
    private static String onConflict(List<String> keys, List<String> insertColumns) {
        List<String> assignments = insertColumns.stream()
                .filter(column -> !keys.contains(column))
                .map(column -> column + " = EXCLUDED." + column)
                .toList();
        return "    ON CONFLICT (" + String.join(", ", keys) + ") DO UPDATE SET " + String.join(", ", assignments) + "\n";
    }

    /** "key AS k" for one key column, "key0 AS k0, key1 AS k1" for a composite key. */
    private static String keyAliases(List<String> keys) {
        if (keys.size() == 1) {
            return keys.getFirst() + " AS k";
        }
        List<String> aliases = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            aliases.add(keys.get(i) + " AS k" + i);
        }
        return String.join(", ", aliases);
    }

    /** Matches prev and loaded rows on the key aliases. */
    private static String keyJoin(int keyCount) {
        if (keyCount == 1) {
            return "p.k = l.k";
        }
        List<String> conditions = new ArrayList<>();
        for (int i = 0; i < keyCount; i++) {
            conditions.add("p.k" + i + " = l.k" + i);
        }
        return String.join(" AND ", conditions);
    }

    /** "schema"."table" of the job's target. */
    private static String targetTable(JobConfig job) {
        return Sql.table(job.getTargetSchema(), job.getTargetTable());
    }
}
