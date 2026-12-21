package com.ss.corp.map.trans.v2.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.RunResult.HandlerError;

/** LegalEntityParentChildHandler with the database mocked: every table comes from config. */
@SuppressWarnings("unchecked")
class LegalEntityParentChildHandlerTest {

    @Test
    void rebuildsTheEdgesFromConfigTablesAndReportsUnmatchedChildren() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(contains("INSERT INTO"), anyMap())).thenReturn(2);
        when(jdbc.query(contains("NOT child_resolved"), anyMap(), any(RowMapper.class)))
                .thenReturn(List.of(new HandlerError("UNMATCHED", "100 -> 200", "not found")));

        HandlerResult result = new LegalEntityParentChildHandler(jdbc).afterLoad(leParentChild(), "run-1");

        assertThat(result.summary()).isEqualTo("edges=2, unresolvedChildren=1");
        assertThat(result.errors()).hasSize(1);
        InOrder order = inOrder(jdbc);
        order.verify(jdbc).update(eq("DELETE FROM \"aur_map_test\".\"le_parent_child_mapping\""), anyMap());
        order.verify(jdbc).update(contains("FROM \"aur_map_test\".\"legal_entity_master\" m"), eq(Map.of("tid", "run-1")));
    }

    @Test
    void insertReadsTheDriverTableAndItsSnapshotColumn() {
        assertThat(LegalEntityParentChildHandler.insertEdges(leParentChild()))
                .contains("FROM \"audit_foundational\".\"archer_legal_entities_g\" src")
                .contains("src.\"as_of_date\" = (SELECT MAX");
    }

    @Test
    void keyIsTheHandlerKeyInConfig() {
        assertThat(new LegalEntityParentChildHandler(null).key()).isEqualTo("le_parent_child");
    }

    /** LE_PARENT_CHILD_MAPPING as in demo/11: DRIVER = archer legal entities, lookup = legal_entity_master. */
    private static JobDefinition leParentChild() {
        var job = TestJobs.job("LE_PARENT_CHILD_MAPPING", "MAPPING", "le_parent_child_mapping", "HANDLER", "parent_le_code");
        return new JobDefinition(job,
                List.of(TestJobs.source("LE", "DRIVER", "audit_foundational", "archer_legal_entities_g",
                                "COMPLETE_SNAPSHOT", null, "as_of_date"),
                        TestJobs.source("MASTER", "JOINED", "aur_map_test", "legal_entity_master", "ALL_ROWS", null, null)),
                List.of(TestJobs.column("LE", "oracle_internal_number", "parent_le_code", "TRIM", null)),
                List.of(), List.of(), List.of());
    }
}
