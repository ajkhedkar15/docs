package com.ss.corp.map.trans.v2.sql;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The LE parent/child handler's SQL. No database needed. */
class LeParentChildSqlTest {

    @Test
    void insertEdgesReadsTheLatestSnapshotOfActiveEntities() {
        String sql = LeParentChildSql.insertEdges("\"m\".\"le_parent_child_mapping\"", "\"m\".\"legal_entity_master\"",
                "\"src\".\"archer_legal_entities_g\"", "as_of_date");
        assertThat(sql)
                .startsWith("INSERT INTO \"m\".\"le_parent_child_mapping\"")
                .contains("FROM \"m\".\"legal_entity_master\" m WHERE UPPER(m.\"le_code\") = UPPER(e.child_code) AND m.\"is_active\"")
                .contains("src.\"as_of_date\" = (SELECT MAX(x.\"as_of_date\") FROM \"src\".\"archer_legal_entities_g\" x)")
                .contains("= 'ACTIVE'")
                .contains("UPPER(e.child_code) <> UPPER(e.parent_code)")          // no self reference
                .doesNotContain("{");
    }

    @Test
    void deleteAndUnmatched() {
        assertThat(LeParentChildSql.deleteEdges("\"m\".\"e\"")).isEqualTo("DELETE FROM \"m\".\"e\"");
        assertThat(LeParentChildSql.unmatchedChildren("\"m\".\"e\"", 10))
                .contains("WHERE NOT child_resolved").endsWith("LIMIT 10");
    }
}
