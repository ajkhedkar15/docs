package com.ss.corp.map.trans.v2.handler;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import com.ss.corp.map.trans.v2.engine.Sql;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.RunResult.HandlerError;

import lombok.RequiredArgsConstructor;

/**
 * Legal Entity parent/child (job LE_PARENT_CHILD_MAPPING, load_mode HANDLER, handler_key "le_parent_child").
 * Rebuilds the job's target table (le_parent_child_mapping) from the DRIVER's latest snapshot (archer legal
 * entities). Children are checked against the job's lookup source (legal_entity_master). All table names come
 * from config.
 * <ul>
 *   <li>Parent = oracle_internal_number of an ACTIVE entity.</li>
 *   <li>Children = child_legal_entities, written as "code - name; code - name; ...".</li>
 *   <li>A child may have several parents. A self reference is skipped.</li>
 *   <li>A child that is not an active legal_entity_master row is kept with child_resolved = false
 *       and recorded as UNMATCHED.</li>
 * </ul>
 * le_parent_code on the master is not filled: the mapping table is the source of truth.
 */
@Component
@RequiredArgsConstructor
public class LegalEntityParentChildHandler implements JobHandler {

    static final String KEY = "le_parent_child";
    private static final int UNMATCHED_LIMIT = 1000;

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

    private final NamedParameterJdbcTemplate jdbc;

    @Override
    public String key() {
        return KEY;
    }

    /** Deletes every edge, inserts the new ones, then reports children that are not active legal entities. */
    @Override
    public HandlerResult afterLoad(JobDefinition definition, String tranId) {
        String edges = edgeTable(definition.job());
        // Start clean: the edges are rebuilt from the source on every run
        jdbc.update("DELETE FROM " + edges, Map.of());
        // Write one edge per parent/child pair from the latest Archer snapshot, resolved against the LE master
        int inserted = jdbc.update(insertEdgesSql(definition), Map.of("tid", tranId));
        // Children not found in the LE master become UNMATCHED error rows
        List<HandlerError> unmatched = unmatchedChildren(edges);
        return new HandlerResult("edges=" + inserted + ", unresolvedChildren=" + unmatched.size(), unmatched);
    }

    /** The edge table is the job's target (le_parent_child_mapping). */
    static String edgeTable(JobConfig job) {
        return Sql.table(job.getTargetSchema(), job.getTargetTable());
    }

    /** INSERT_EDGES filled with the edge table, the master (lookup source) and the DRIVER (archer legal entities). */
    static String insertEdgesSql(JobDefinition definition) {
        SourceConfig driver = definition.driver();
        SourceConfig master = definition.referenceSource();
        return Sql.fill(INSERT_EDGES,
                "edges", edgeTable(definition.job()),
                "master", Sql.table(master.getSourceSchema(), master.getSourceTable()),
                "source", Sql.table(driver.getSourceSchema(), driver.getSourceTable()),
                "snapshot", Sql.quote(driver.getSnapshotColumn()));
    }

    /** Edges whose child is not an active legal_entity_master row, as UNMATCHED error rows. */
    private List<HandlerError> unmatchedChildren(String edges) {
        String sql = "SELECT parent_le_code, child_le_code, child_le_name FROM " + edges
                + " WHERE NOT child_resolved ORDER BY 1, 2 LIMIT " + UNMATCHED_LIMIT;
        return jdbc.query(sql, Map.of(), (row, i) -> new HandlerError("UNMATCHED",
                row.getString("parent_le_code") + " -> " + row.getString("child_le_code"),
                "Child legal entity '" + row.getString("child_le_code") + "' (" + row.getString("child_le_name")
                        + ") is not an active legal_entity_master row"));
    }
}
