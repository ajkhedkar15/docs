package com.ss.corp.map.trans.v2.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.ss.corp.map.trans.v2.entity.ColumnConfig;
import com.ss.corp.map.trans.v2.entity.FilterConfig;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.JoinCondition;
import com.ss.corp.map.trans.v2.entity.JoinConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.engine.JobRunner;
import com.ss.corp.map.trans.v2.model.JobDefinition;

/** Checks the SQL V2 builds for a Legal Entity style job (driver + LEFT join + filter). No database needed. */
class JobSqlTest {

    private final JobSql jobSql = new JobSql();

    @Test
    void loadUpsertsWhenSync() {
        SqlStatement load = jobSql.load(legalEntityJob("SYNC"));
        assertThat(load.sql())
                .contains("src_le AS (SELECT t.* FROM \"audit_foundational_v1\".\"archer_legal_entities_g\" t WHERE t.\"as_of_date\" = (SELECT MAX")
                .contains("LEFT JOIN src_msi_le msi_le ON TRIM(le.\"oracle_internal_number\"::text) = TRIM(msi_le.\"legal_entity_code\"::text)")
                .contains("UPPER(TRIM(s.\"le__company_status\"::text)) = :f0_company_status")
                .contains("ON CONFLICT (\"le_code\") DO UPDATE SET \"le_name\" = EXCLUDED.\"le_name\"");
        assertThat(load.params()).containsEntry("f0_company_status", "ACTIVE");
    }

    @Test
    void fullReloadHasNoOnConflict() {
        assertThat(jobSql.load(legalEntityJob("FULL_RELOAD")).sql()).doesNotContain("ON CONFLICT");
    }

    @Test
    void badColumnNameIsRefused() {
        JobDefinition definition = legalEntityJob("SYNC");
        definition.columns().getFirst().setSourceColumn("x; drop table y");
        assertThatThrownBy(() -> jobSql.load(definition)).isInstanceOf(TransformationException.class);
    }

    @Test
    void emptyLoadNeverWipesTarget() {
        JobConfig job = legalEntityJob("SYNC").job();
        assertThatThrownBy(() -> JobRunner.checkRowCounts(job, 10, 0)).hasMessageContaining("previous data kept");
        job.setMaxDropPercent(new BigDecimal("20"));
        assertThatThrownBy(() -> JobRunner.checkRowCounts(job, 10, 7)).hasMessageContaining("max_drop_percent");
        JobRunner.checkRowCounts(job, 10, 9);   // 10% drop is allowed
    }

    @Test
    void fallbackAndSplitArrayTransforms() {
        JobDefinition definition = legalEntityJob("SYNC");
        ColumnConfig name = definition.columns().get(1);
        name.setTransform("FALLBACK");
        name.setConstantValue("legal_entity_code");
        definition.columns().get(2).setTransform("SPLIT_ARRAY");
        String sql = jobSql.load(definition).sql();
        assertThat(sql)
                .contains("COALESCE(NULLIF(TRIM(s.\"le__legal_entity_name\"::text), ''), "
                        + "NULLIF(TRIM(s.\"le__legal_entity_code\"::text), '')) AS \"le_name\"")
                .contains("le.\"legal_entity_code\" AS \"le__legal_entity_code\"")
                .contains("ARRAY(SELECT TRIM(part) FROM unnest(string_to_array(s.\"msi_le__key\"::text, ','))");
    }

    @Test
    void syncDeactivationCanAlsoSetAStatus() {
        JobConfig job = legalEntityJob("SYNC").job();
        assertThat(jobSql.deactivateMissingRows(job, "t1").sql()).doesNotContain("inactiveStatus");
        job.setInactiveStatusColumn("ae_status");
        job.setInactiveStatusValue("Inactive");
        SqlStatement deactivate = jobSql.deactivateMissingRows(job, "t1");
        assertThat(deactivate.sql()).contains(", \"ae_status\" = :inactiveStatus");
        assertThat(deactivate.params()).containsEntry("inactiveStatus", "Inactive");
    }

    /** LEGAL_ENTITY_MASTER_LOAD as configured in the live tables (shortened to 3 columns). */
    private static JobDefinition legalEntityJob(String loadMode) {
        JobConfig job = new JobConfig();
        job.setJobCode("LEGAL_ENTITY_MASTER_LOAD");
        job.setJobType("MASTER");
        job.setTargetSchema("aur_map_test");
        job.setTargetTable("legal_entity_master");
        job.setBusinessKeyColumns(new String[] {"le_code"});
        job.setLoadMode(loadMode);
        return new JobDefinition(job,
                List.of(source("LE", "DRIVER", "audit_foundational_v1", "archer_legal_entities_g"),
                        source("MSI_LE", "JOINED", "aur_shared_foundational", "msi_ref_legal_entity_details_g")),
                List.of(column("LE", "oracle_internal_number", "le_code", "TRIM"),
                        column("LE", "legal_entity_name", "le_name", "TRIM"),
                        column("MSI_LE", "key", "le_key", "NULLIF_EMPTY")),
                List.of(filter()), List.of(join()), List.of(condition()));
    }

    private static SourceConfig source(String alias, String role, String schema, String table) {
        SourceConfig source = new SourceConfig();
        source.setAlias(alias);
        source.setRole(role);
        source.setSourceSchema(schema);
        source.setSourceTable(table);
        source.setLatestMode("COMPLETE_SNAPSHOT");
        source.setSnapshotColumn("as_of_date");
        return source;
    }

    private static ColumnConfig column(String alias, String sourceColumn, String target, String transform) {
        ColumnConfig column = new ColumnConfig();
        column.setSourceAlias(alias);
        column.setSourceColumn(sourceColumn);
        column.setTargetColumn(target);
        column.setTransform(transform);
        return column;
    }

    private static FilterConfig filter() {
        FilterConfig filter = new FilterConfig();
        filter.setSourceAlias("LE");
        filter.setSourceColumn("company_status");
        filter.setOperator("EQ");
        filter.setFilterValues(new String[] {"Active"});
        filter.setCaseInsensitive(true);
        return filter;
    }

    private static JoinConfig join() {
        JoinConfig join = new JoinConfig();
        join.setId(3L);
        join.setJoinOrdinal(1);
        join.setLeftAlias("LE");
        join.setRightAlias("MSI_LE");
        join.setJoinType("LEFT");
        return join;
    }

    private static JoinCondition condition() {
        JoinCondition condition = new JoinCondition();
        condition.setJoinId(3L);
        condition.setLeftColumn("oracle_internal_number");
        condition.setRightColumn("legal_entity_code");
        condition.setNormalize("TRIM");
        return condition;
    }
}
