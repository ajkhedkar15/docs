package com.ss.corp.map.trans.v2.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.ss.corp.map.trans.v2.engine.SqlExpressions.MatchFormat;
import com.ss.corp.map.trans.v2.engine.SqlExpressions.Normalize;
import com.ss.corp.map.trans.v2.engine.SqlExpressions.Transform;
import com.ss.corp.map.trans.v2.entity.ColumnConfig;
import com.ss.corp.map.trans.v2.entity.FilterConfig;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.JoinCondition;
import com.ss.corp.map.trans.v2.entity.JoinConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.model.JobDefinition;

/** Turns a {@link JobDefinition} into {@link SqlParts}. Pure string building: no database access. */
final class SqlPartsBuilder {

    private static final String SEPARATOR = "__";

    private final JobDefinition definition;
    private final String driver;
    private final Map<String, Object> params = new LinkedHashMap<>();

    private SqlPartsBuilder(JobDefinition definition) {
        this.definition = definition;
        this.driver = JobDefinition.alias(definition.driver().getAlias());
    }

    /** Builds all the parts for one job. */
    static SqlParts build(JobDefinition definition) {
        return new SqlPartsBuilder(definition).build();
    }

    /** {@code s."alias__column"}: how a source column is referenced after the join. */
    static String ref(String alias, String column) {
        return SqlParts.ROW + "." + Sql.quote(alias + SEPARATOR + column);
    }

    /** Builds each part in turn and puts them together. */
    private SqlParts build() {
        // One CTE per source table, with its latest rows and its own filters
        String sourceCtes = sourceCtes();
        // The FROM clause: the driver joined to every other source, in join_ordinal order
        String relation = joinedRelation();
        // One SQL expression per target column, from the column config and its transform
        Map<String, String> columns = columnExpressions();
        // The business key columns and their expressions (ON CONFLICT and "one row per key" use them)
        List<ColumnConfig> keys = definition.keyColumns();
        List<String> keyColumns = keys.stream().map(ColumnConfig::getTargetColumn).toList();
        List<String> keyExprs = keyColumns.stream().map(columns::get).toList();
        // Which row wins when a key has several: by key, then latest_row_order
        List<String> orderBy = new ArrayList<>(keyExprs);
        orderBy.addAll(latestRowOrder());
        // All parts together; JobSql puts them into the final statements
        return new SqlParts(sourceCtes, relation, columns, evidenceColumns(), keyColumns, keyExprs, keyNotBlank(keys),
                driverFilters(), orderBy, params);
    }

    // Sources

    /** One CTE per source: {@code src_le AS (...)}. Filters of JOINED sources go inside their CTE. */
    private String sourceCtes() {
        List<String> ctes = new ArrayList<>();
        for (SourceConfig source : definition.sourcesInJoinOrder()) {
            String alias = JobDefinition.alias(source.getAlias());
            // Driver filters are applied later on "s". Joined filters stay inside the CTE,
            // so a LEFT JOIN still keeps driver rows that have no match.
            List<String> filters = alias.equals(driver) ? List.of() : sourceFilters(alias);
            ctes.add("src_" + alias + " AS (" + withListValues(alias, currentRows(source, filters)) + ")");
        }
        return String.join(",\n", ctes);
    }

    /** The rows of one source that count as "current", plus its filters. */
    static String currentRows(SourceConfig source, List<String> filters) {
        String table = Sql.table(source.getSourceSchema(), source.getSourceTable());
        String sql = switch (source.getLatestMode()) {
            case "ALL_ROWS" -> "SELECT t.* FROM " + table + " t WHERE TRUE";
            case "COMPLETE_SNAPSHOT" -> completeSnapshotRows(source, table);
            case "PER_KEY_LATEST" -> perKeyLatestRows(source, table);
            default -> throw TransformationException.config("Unsupported latest_mode: " + source.getLatestMode());
        };
        return filters.isEmpty() ? sql : sql + " AND " + String.join(" AND ", filters);
    }

    /** Only rows of the latest snapshot date: snapshot_column = MAX(snapshot_column). */
    private static String completeSnapshotRows(SourceConfig source, String table) {
        String snapshot = Sql.quote(source.getSnapshotColumn());
        return "SELECT t.* FROM " + table + " t WHERE t." + snapshot
                + " = (SELECT MAX(m." + snapshot + ") FROM " + table + " m)";
    }

    /** The latest row(s) of each source key. Ties are kept so duplicates stay visible. */
    private static String perKeyLatestRows(SourceConfig source, String table) {
        String key = "TRIM(x." + Sql.quote(source.getBusinessKeyColumn()) + "::text)";
        String order = "x." + Sql.quote(source.getSnapshotColumn()) + " DESC NULLS LAST";
        return "SELECT t.* FROM (SELECT x.*, RANK() OVER (PARTITION BY " + key + " ORDER BY " + order
                + ") AS map_latest_rank FROM " + table + " x WHERE NULLIF(" + key + ", '') IS NOT NULL) t"
                + " WHERE t.map_latest_rank = 1";
    }

    /**
     * For each LIST join condition on this source: one row per list value, in a column such as
     * {@code list__risk_instances} (see {@link #listColumn}). A row with an empty list is kept (value NULL), so
     * LEFT JOINs still work. The join then compares these value columns with a plain "=", which PostgreSQL can hash.
     */
    private String withListValues(String alias, String rows) {
        Map<String, String> lists = new LinkedHashMap<>(); // value column -> unnest(...) expression
        for (JoinConfig join : definition.joins()) {
            for (JoinCondition condition : definition.conditionsOf(join)) {
                Normalize normalize = SqlExpressions.parse(Normalize.class, condition.getNormalize(), "join normalize");
                boolean isLeft = JobDefinition.alias(join.getLeftAlias()).equals(alias);
                boolean isRight = JobDefinition.alias(join.getRightAlias()).equals(alias);
                if (normalize != Normalize.LIST || !(isLeft || isRight)) {
                    continue;
                }
                MatchFormat left = SqlExpressions.format(condition.getLeftFormat());
                MatchFormat right = SqlExpressions.format(condition.getRightFormat());
                String side = isLeft ? condition.getLeftColumn() : condition.getRightColumn();
                // side may name several columns ("sme_id, svp_id"): their values form one list
                List<String> columns = splitNames(side).stream().map(column -> "t." + Sql.quote(column)).toList();
                lists.put(listColumn(side),
                        SqlExpressions.listValues(columns, isLeft ? left : right, MatchFormat.matchOn(left, right)));
            }
        }
        if (lists.isEmpty()) {
            return rows;
        }
        StringBuilder sql = new StringBuilder("SELECT t.*");
        StringBuilder from = new StringBuilder(" FROM (" + rows + ") t");
        int i = 0;
        for (Map.Entry<String, String> list : lists.entrySet()) {
            sql.append(", l").append(i).append(".v AS ").append(Sql.quote(list.getKey()));
            from.append(" LEFT JOIN LATERAL ").append(list.getValue()).append(" AS l").append(i).append("(v) ON TRUE");
            i++;
        }
        return sql.append(from).toString();
    }

    /**
     * Name of the value column a LIST join condition adds to its source: "list__" plus the column name(s),
     * e.g. list__risk_instances. An EVIDENCE column can count it.
     */
    private static String listColumn(String columns) {
        return "list__" + String.join("__", splitNames(columns));
    }

    /** "a, b" -> [a, b]: a join condition column may name several columns. */
    private static List<String> splitNames(String columns) {
        return Arrays.stream(columns.split(",")).map(String::trim).toList();
    }

    /** Filters configured on one source, written against its raw columns {@code t."col"}. */
    private List<String> sourceFilters(String alias) {
        List<String> filters = new ArrayList<>();
        for (FilterConfig filter : definition.filters()) {
            if (definition.aliasOrDriver(filter.getSourceAlias()).equals(alias)) {
                filters.add(SqlExpressions.filter("t." + Sql.quote(filter.getSourceColumn()), filter, params));
            }
        }
        return filters;
    }

    // Joins

    /** {@code (SELECT le."col" AS "le__col", ... FROM src_le le LEFT JOIN src_msi_le msi_le ON ...) s} */
    private String joinedRelation() {
        List<String> select = new ArrayList<>();
        usedColumns().forEach((alias, columns) -> columns.forEach(column ->
                select.add(alias + "." + Sql.quote(column) + " AS " + Sql.quote(alias + SEPARATOR + column))));

        StringBuilder from = new StringBuilder("src_" + driver + " " + driver);
        for (JoinConfig join : definition.joins()) {
            String right = JobDefinition.alias(join.getRightAlias());
            String joinType = "LEFT".equalsIgnoreCase(join.getJoinType()) ? "LEFT JOIN" : "INNER JOIN";
            from.append("\n        ").append(joinType).append(" src_").append(right).append(' ').append(right)
                    .append(" ON ").append(joinCondition(join));
        }
        return "(SELECT " + String.join(", ", select) + "\n        FROM " + from + ") " + SqlParts.ROW;
    }

    /** All conditions of one join, ANDed. Both sides are normalized the same way. */
    private String joinCondition(JoinConfig join) {
        List<String> conditions = new ArrayList<>();
        for (JoinCondition condition : definition.conditionsOf(join)) {
            Normalize normalize = SqlExpressions.parse(Normalize.class, condition.getNormalize(), "join normalize");
            if (normalize == Normalize.LIST) {
                // each source carries its list values in a list__<column> column (see withListValues)
                String left = Sql.quote(listColumn(condition.getLeftColumn()));
                String right = Sql.quote(listColumn(condition.getRightColumn()));
                conditions.add(JobDefinition.alias(join.getLeftAlias()) + "." + left + " = "
                        + JobDefinition.alias(join.getRightAlias()) + "." + right);
                continue;
            }
            String left = JobDefinition.alias(join.getLeftAlias()) + "." + Sql.quote(condition.getLeftColumn());
            String right = JobDefinition.alias(join.getRightAlias()) + "." + Sql.quote(condition.getRightColumn());
            conditions.add(SqlExpressions.normalize(left, normalize) + " = " + SqlExpressions.normalize(right, normalize));
        }
        if (conditions.isEmpty()) {
            throw TransformationException.config("Join " + join.getId() + " of " + definition.jobCode() + " has no conditions");
        }
        return String.join(" AND ", conditions);
    }

    /** Per alias, the source columns the statements use: mapped and fallback columns, filters, latest_row_order. */
    private Map<String, Set<String>> usedColumns() {
        Map<String, Set<String>> used = new LinkedHashMap<>();
        for (ColumnConfig column : definition.columns()) {
            if (!"CONSTANT".equals(column.getTransform())) {
                add(used, definition.aliasOrDriver(column.getSourceAlias()), column.getSourceColumn());
            }
            if ("FALLBACK".equals(column.getTransform())) {
                add(used, definition.aliasOrDriver(column.getSourceAlias()), column.getConstantValue());
            }
        }
        for (FilterConfig filter : definition.filters()) {
            add(used, definition.aliasOrDriver(filter.getSourceAlias()), filter.getSourceColumn());
        }
        for (String[] order : parseLatestRowOrder(definition.job())) {
            add(used, driver, order[0]);
        }
        return used;
    }

    /** Adds a column to an alias's set (keeps order, no duplicates). */
    private static void add(Map<String, Set<String>> map, String alias, String column) {
        map.computeIfAbsent(alias, key -> new LinkedHashSet<>()).add(column);
    }

    // Columns, keys, filters, ordering

    /**
     * Target column -> SQL expression. CONSTANT columns become bound parameters named c_<target>.
     * FALLBACK reads the column named in constant_value (same alias) when the source column is blank.
     */
    private Map<String, String> columnExpressions() {
        Map<String, String> expressions = new LinkedHashMap<>();
        for (ColumnConfig column : definition.columns()) {
            Transform transform = SqlExpressions.parse(Transform.class, column.getTransform(), "transform");
            if (transform == Transform.CONSTANT) {
                params.put("c_" + column.getTargetColumn(), column.getConstantValue());
                expressions.put(column.getTargetColumn(), ":c_" + column.getTargetColumn());
            } else if (transform == Transform.EVIDENCE) {
                // e.g. {"ruleCode": ...} || {"count": distinct employee ids behind this key}
                params.put("c_" + column.getTargetColumn(), column.getConstantValue());
                String ref = ref(definition.aliasOrDriver(column.getSourceAlias()), column.getSourceColumn());
                expressions.put(column.getTargetColumn(), SqlExpressions.evidence("c_" + column.getTargetColumn(), ref));
            } else if (transform == Transform.FALLBACK) {
                String alias = definition.aliasOrDriver(column.getSourceAlias());
                expressions.put(column.getTargetColumn(), SqlExpressions.fallback(
                        ref(alias, column.getSourceColumn()), ref(alias, column.getConstantValue())));
            } else {
                String ref = ref(definition.aliasOrDriver(column.getSourceAlias()), column.getSourceColumn());
                expressions.put(column.getTargetColumn(), SqlExpressions.transform(ref, transform));
            }
        }
        return expressions;
    }

    /** Target columns with transform EVIDENCE. When there are any, src groups the rows by the business key. */
    private Set<String> evidenceColumns() {
        Set<String> evidence = new LinkedHashSet<>();
        for (ColumnConfig column : definition.columns()) {
            if ("EVIDENCE".equalsIgnoreCase(column.getTransform())) {
                evidence.add(column.getTargetColumn());
            }
        }
        return evidence;
    }

    /** "every key column is present", e.g. {@code NULLIF(TRIM(s."le__oracle_internal_number"::text), '') IS NOT NULL}. */
    private String keyNotBlank(List<ColumnConfig> keys) {
        List<String> checks = new ArrayList<>();
        for (ColumnConfig key : keys) {
            Transform transform = SqlExpressions.parse(Transform.class, key.getTransform(), "transform");
            String ref = transform == Transform.CONSTANT ? null
                    : ref(definition.aliasOrDriver(key.getSourceAlias()), key.getSourceColumn());
            checks.add(SqlExpressions.notBlank(ref, transform));
        }
        return checks.size() == 1 ? checks.getFirst() : "(" + String.join(" AND ", checks) + ")";
    }

    /** Filters configured on the DRIVER, written against the joined row set {@code s}. */
    private List<String> driverFilters() {
        List<String> filters = new ArrayList<>();
        for (FilterConfig filter : definition.filters()) {
            if (definition.aliasOrDriver(filter.getSourceAlias()).equals(driver)) {
                filters.add(SqlExpressions.filter(ref(driver, filter.getSourceColumn()), filter, params));
            }
        }
        return filters;
    }

    /** latest_row_order as ORDER BY terms on {@code s}, e.g. {@code s."le__as_of_date" DESC NULLS LAST}. */
    private List<String> latestRowOrder() {
        return parseLatestRowOrder(definition.job()).stream()
                .map(order -> ref(driver, order[0]) + " " + order[1] + " NULLS LAST")
                .toList();
    }

    /** "col [ASC|DESC], ..." as {column, direction} pairs. Direction defaults to DESC. */
    private static List<String[]> parseLatestRowOrder(JobConfig job) {
        List<String[]> result = new ArrayList<>();
        if (job.getLatestRowOrder() == null || job.getLatestRowOrder().isBlank()) {
            return result;
        }
        for (String part : job.getLatestRowOrder().split(",")) {
            String[] tokens = part.trim().split("\\s+");
            String direction = tokens.length == 2 ? tokens[1].toUpperCase(Locale.ROOT) : "DESC";
            if (tokens.length > 2 || !(direction.equals("ASC") || direction.equals("DESC"))) {
                throw TransformationException.config("latest_row_order '" + part.trim() + "' must be '<column> [ASC|DESC]'");
            }
            result.add(new String[] {tokens[0], direction});
        }
        return result;
    }
}
