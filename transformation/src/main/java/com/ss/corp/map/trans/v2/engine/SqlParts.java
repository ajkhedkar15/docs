package com.ss.corp.map.trans.v2.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The pieces every statement of one job is built from. Made by {@link SqlPartsBuilder}.
 *
 * <pre>
 * WITH src_le AS (latest LE rows),  src_msi_le AS (latest MSI_LE rows + MSI_LE filters)      &lt;- sourceCtes
 * ... FROM (SELECT le."company_status" AS "le__company_status", ...
 *           FROM src_le le LEFT JOIN src_msi_le msi_le ON ...) s                             &lt;- relation
 * </pre>
 *
 * @param sourceCtes    one CTE per source, comma separated
 * @param relation      all sources joined into one row set called {@code s}; its columns are {@code alias__column}
 * @param columns       target column -> SQL expression over {@code s}, in config order
 * @param evidenceColumns target columns with transform EVIDENCE (aggregates: src groups by the key)
 * @param keyColumns    business key target column names
 * @param keyExprs      SQL expression of each business key column
 * @param keyNotBlank   condition: every key part is present
 * @param driverFilters filters configured on the DRIVER (applied on {@code s})
 * @param orderBy       keys, then latest_row_order: decides the first row per key
 * @param params        bound parameter values (filter values, constants)
 */
record SqlParts(
        String sourceCtes,
        String relation,
        Map<String, String> columns,
        Set<String> evidenceColumns,
        List<String> keyColumns,
        List<String> keyExprs,
        String keyNotBlank,
        List<String> driverFilters,
        List<String> orderBy,
        Map<String, Object> params) {

    /** Name of the joined row set. */
    static final String ROW = "s";

    /** The key expressions, comma separated (for PARTITION BY / DISTINCT ON / GROUP BY). */
    String keyList() {
        return String.join(", ", keyExprs);
    }

    /** The key as one text value for reports; a composite key is joined with '|'. */
    String keyText() {
        if (keyExprs.size() == 1) {
            return keyExprs.getFirst();
        }
        List<String> parts = keyExprs.stream().map(expr -> "(" + expr + ")::text").toList();
        return "concat_ws('|', " + String.join(", ", parts) + ")";
    }

    /** A row is loaded when its key is present and it passes every DRIVER filter. */
    String loadableCondition() {
        List<String> conditions = new ArrayList<>();
        conditions.add(keyNotBlank);
        conditions.addAll(driverFilters);
        return String.join("\n      AND ", conditions);
    }
}
