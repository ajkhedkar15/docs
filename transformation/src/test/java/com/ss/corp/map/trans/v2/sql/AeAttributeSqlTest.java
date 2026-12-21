package com.ss.corp.map.trans.v2.sql;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The AE attribute handler's SQL. No database needed. */
class AeAttributeSqlTest {

    private static final String TARGET = "\"aur_map_test\".\"auditable_entity_attributes\"";

    @Test
    void buildTagsUsesTheEngineRowsTheAeTableAndTheConfigTables() {
        String sql = AeAttributeSql.buildTags("WITH src AS (SELECT 1)", "\"aur_map_test\".\"auditable_entity\"");
        assertThat(sql)
                .contains("CREATE TEMP TABLE \"ae_attribute_tags\" ON COMMIT DROP AS")
                .contains("WITH src AS (SELECT 1)")
                .contains("FROM \"aur_map_test\".\"auditable_entity\" ae")
                .contains("\"aur_transformation\".\"ae_attribute_type_mapping\"")
                .contains("\"aur_transformation\".\"ae_attribute_metadata\"(src.label_names")
                .doesNotContain("{");
    }

    @Test
    void tagNotInMasterOrInactiveThereIsWrittenInactive() {
        String sql = AeAttributeSql.upsert(TARGET);
        assertThat(sql)
                .contains("CASE WHEN resolution_status IN ('UNMATCHED', 'MASTER_INACTIVE') THEN :inactive")
                .contains("ELSE attr_status END")
                .contains("INSERT INTO " + TARGET)
                .contains("WHERE ae_exists")
                .contains("WHERE a.origin = 'M7'");
    }

    @Test
    void directMatchStripsBracesQuotesAndCommas() {
        String sql = AeAttributeSql.resolve("\"aur_map_test\".\"legal_entity_master\"", "le_code", "DIRECT",
                "source_attr_id", "le_code");
        assertThat(sql)
                .contains("LEFT JOIN \"aur_map_test\".\"legal_entity_master\" m ON TRIM(m.\"le_code\"::text) = "
                        + "TRIM(regexp_replace(g.\"source_attr_id\"::text, '[{}\"'',]', '', 'g'))")
                .contains("COUNT(m.\"le_code\") AS found")
                .contains("WHEN c.found = 0 THEN 'UNMATCHED'")
                .contains("WHEN c.found > 1 THEN 'AMBIGUOUS'")
                .contains("ELSE 'MASTER_INACTIVE' END");
    }

    @Test
    void nameMatchIgnoresCaseAndSpaces() {
        String sql = AeAttributeSql.resolve("\"aur_map_test\".\"location_master\"", "location_id", "NAME",
                "attr_name", "location_name");
        assertThat(sql).contains("ON LOWER(TRIM(m.\"location_name\"::text)) = LOWER(TRIM(g.\"attr_name\"::text))");
    }

    @Test
    void removedTagsAreCountedThenSetInactiveNeverDeleted() {
        assertThat(AeAttributeSql.countRemoved(TARGET))
                .contains("AS removed").contains("AS current").contains("FROM " + TARGET + " a");
        assertThat(AeAttributeSql.inactivateRemoved(TARGET))
                .startsWith("UPDATE " + TARGET + " a SET attr_status = :inactive")
                .contains("removed_from_source_on = (NOW() AT TIME ZONE 'UTC')")
                .contains("NOT EXISTS (SELECT 1 FROM \"ae_attribute_tags\" g")
                .doesNotContain("DELETE");
    }

    @Test
    void reportAndSummaryReadTheTagTable() {
        assertThat(AeAttributeSql.problems(50))
                .contains("resolution_status IN ('UNMATCHED', 'AMBIGUOUS')").endsWith("LIMIT 50");
        assertThat(AeAttributeSql.summary()).contains("AS written_inactive FROM \"ae_attribute_tags\"");
        assertThat(AeAttributeSql.rules()).contains("\"aur_transformation\".\"ae_attribute_resolution_config\" WHERE enabled");
        assertThat(AeAttributeSql.masterJob()).contains("WHERE job_type = 'MASTER' AND target_table = :table");
    }
}
