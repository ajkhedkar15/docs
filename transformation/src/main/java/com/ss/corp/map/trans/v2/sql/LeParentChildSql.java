package com.ss.corp.map.trans.v2.sql;

/**
 * Every SQL statement of the LE parent/child handler ({@code LegalEntityParentChildHandler}), in one place.
 * The handler only decides the order and runs them; this class only builds the SQL text.
 */
public final class LeParentChildSql {

    /** Splits child_legal_entities into one (parent, child code, child name) row per entry. */
    private static final String INSERT_EDGES = """
            INSERT INTO {edges} (parent_le_code, child_le_code, child_le_name, child_resolved, transformation_id)
            SELECT DISTINCT ON (e.parent_code, e.child_code)
                e.parent_code, e.child_code, e.child_name,
                EXISTS (SELECT 1 FROM {master} m WHERE UPPER(m."le_code") = UPPER(e.child_code) AND m."is_active"),
                :tid
            FROM (
                SELECT TRIM(src."oracle_internal_number"::text) AS parent_code,
                    split_part(TRIM(split_part(TRIM(token), '-', 1)), ' ', 1) AS child_code,
                    CASE WHEN position('-' IN TRIM(token)) > 0
                         THEN NULLIF(TRIM(substr(TRIM(token), position('-' IN TRIM(token)) + 1)), '')
                    END AS child_name
                FROM {source} src
                CROSS JOIN LATERAL regexp_split_to_table(src."child_legal_entities", '\\s*;\\s*') token
                WHERE src.{snapshot} = (SELECT MAX(x.{snapshot}) FROM {source} x)
                  AND UPPER(TRIM(src."company_status"::text)) = 'ACTIVE'
                  AND NULLIF(TRIM(src."oracle_internal_number"::text), '') IS NOT NULL
                  AND NULLIF(TRIM(token), '') IS NOT NULL
            ) e
            WHERE NULLIF(e.child_code, '') IS NOT NULL
              AND UPPER(e.child_code) <> UPPER(e.parent_code)
            ORDER BY e.parent_code, e.child_code, e.child_name NULLS LAST""";

    private LeParentChildSql() {
    }

    /** Empties the edge table (it is rebuilt on every run). */
    public static String deleteEdges(String edges) {
        return "DELETE FROM " + edges;
    }

    /**
     * Inserts one edge per parent/child pair of the source's latest snapshot.
     *
     * @param edges    "schema"."table" of the edge table (the job's target)
     * @param master   "schema"."table" of legal_entity_master (to flag unresolved children)
     * @param source   "schema"."table" of the archer legal entities (the job's DRIVER)
     * @param snapshot the source's snapshot column (as_of_date)
     */
    public static String insertEdges(String edges, String master, String source, String snapshot) {
        return Sql.fill(INSERT_EDGES, "edges", edges, "master", master, "source", source,
                "snapshot", Sql.quote(snapshot));
    }

    /** Edges whose child is not an active legal_entity_master row, at most {@code limit}. */
    public static String unmatchedChildren(String edges, int limit) {
        return "SELECT parent_le_code, child_le_code, child_le_name FROM " + edges
                + " WHERE NOT child_resolved ORDER BY 1, 2 LIMIT " + limit;
    }
}
