package com.ss.corp.map.trans.v2.handler;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import com.ss.corp.map.trans.v2.sql.LeParentChildSql;
import com.ss.corp.map.trans.v2.sql.Sql;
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
        jdbc.update(LeParentChildSql.deleteEdges(edges), Map.of());
        // Write one edge per parent/child pair from the latest Archer snapshot, resolved against the LE master
        int inserted = jdbc.update(insertEdges(definition), Map.of("tid", tranId));
        // Children not found in the LE master become UNMATCHED error rows
        List<HandlerError> unmatched = unmatchedChildren(edges);
        return new HandlerResult("edges=" + inserted + ", unresolvedChildren=" + unmatched.size(), unmatched);
    }

    /** The edge table is the job's target (le_parent_child_mapping). */
    static String edgeTable(JobConfig job) {
        return Sql.table(job.getTargetSchema(), job.getTargetTable());
    }

    /** The insert, with the edge table, the master (lookup source) and the DRIVER (archer legal entities) from config. */
    static String insertEdges(JobDefinition definition) {
        SourceConfig driver = definition.driver();
        SourceConfig master = definition.referenceSource();
        return LeParentChildSql.insertEdges(edgeTable(definition.job()),
                Sql.table(master.getSourceSchema(), master.getSourceTable()),
                Sql.table(driver.getSourceSchema(), driver.getSourceTable()), driver.getSnapshotColumn());
    }

    /** Edges whose child is not an active legal_entity_master row, as UNMATCHED error rows. */
    private List<HandlerError> unmatchedChildren(String edges) {
        return jdbc.query(LeParentChildSql.unmatchedChildren(edges, UNMATCHED_LIMIT), Map.of(), (row, i) -> new HandlerError("UNMATCHED",
                row.getString("parent_le_code") + " -> " + row.getString("child_le_code"),
                "Child legal entity '" + row.getString("child_le_code") + "' (" + row.getString("child_le_name")
                        + ") is not an active legal_entity_master row"));
    }
}
