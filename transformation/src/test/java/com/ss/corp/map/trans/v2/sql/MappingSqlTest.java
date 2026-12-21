package com.ss.corp.map.trans.v2.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.entity.ColumnConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.model.JobDefinition;

/** The SQL of a recommendation mapping (EST_MODEL_MAPPING): LIST joins, formats, evidence, latest rows. */
class MappingSqlTest {

    private final JobSql jobSql = new JobSql();

    @Test
    void listJoinSplitsEachSideWithItsFormatAndJoinsOnPlainEquals() {
        String sql = jobSql.load(TestJobs.estModelMapping()).sql();
        // RMG first names vs Archer "First Last": both sides are compared on first name only
        assertThat(sql)
                .contains("\"match_keys\"(concat_ws(';', t.\"model_owners\"::text), 'FIRST_ONLY', 'FIRST')) AS l1(v)")
                .contains("\"match_keys\"(concat_ws(';', t.\"employee_name\"::text), 'FIRST_LAST', 'FIRST')) AS l0(v)")
                .contains("INNER JOIN src_emp emp ON rmg.\"list__model_owners\" = emp.\"list__employee_name\"")
                .contains("INNER JOIN src_est est ON emp.\"list__service_id\" = est.\"list__est_service_id\"");
    }

    @Test
    void sideWithSeveralColumnsBecomesOneList() {
        JobDefinition definition = TestJobs.estModelMapping();
        definition.joinConditions().get(1).setLeftColumn("model_owners, backup_owner");
        String sql = jobSql.load(definition).sql();
        assertThat(sql)
                .contains("concat_ws(';', t.\"model_owners\"::text, t.\"backup_owner\"::text)")
                .contains("rmg.\"list__model_owners__backup_owner\" = emp.\"list__employee_name\"");
    }

    @Test
    void sourceLatestModes() {
        String sql = jobSql.load(TestJobs.estModelMapping()).sql();
        // PER_KEY_LATEST: latest row(s) per key, ties kept
        assertThat(sql).contains("RANK() OVER (PARTITION BY TRIM(x.\"model_id\"::text) ORDER BY x.\"as_of_date\" DESC NULLS LAST)")
                .contains("WHERE t.map_latest_rank = 1");
        // COMPLETE_SNAPSHOT: every row of the latest date
        assertThat(sql).contains("t.\"as_of_date\" = (SELECT MAX(m.\"as_of_date\") FROM \"audit_foundational\".\"archer_or_employee_mapping_g\" m)");
        // ALL_ROWS: no date condition
        assertThat(sql).contains("(SELECT t.* FROM \"aur_map_test\".\"model_master\" t WHERE TRUE)");
    }

    @Test
    void evidenceGroupsByThePairAndCountsDistinctEmployees() {
        var load = jobSql.load(TestJobs.estModelMapping());
        assertThat(load.sql())
                .contains("(CAST(:c_evidence AS jsonb) || jsonb_build_object('count', COUNT(DISTINCT s.\"emp__employee_id\"::text))) AS \"evidence\"")
                .contains("GROUP BY s.\"est__est_business_func_id\", s.\"model__model_id\"")
                .contains("ON CONFLICT (\"business_function_id\", \"model_id\") DO UPDATE SET \"evidence\" = EXCLUDED.\"evidence\"")
                .doesNotContain("DISTINCT ON");
        assertThat(load.params()).containsEntry("c_evidence", "{\"ruleCode\": \"EST_MODEL_OWNER_MAPPING\"}");
    }

    @Test
    void nonKeyColumnTakesTheFirstValueWhenRowsAreGrouped() {
        JobDefinition definition = TestJobs.estModelMapping();
        definition.columns().add(TestJobs.column("MODEL", "model_name", "model_name", "TRIM", null));
        assertThat(jobSql.load(definition).sql())
                .contains("(array_agg(TRIM(s.\"model__model_name\"::text)))[1] AS \"model_name\"");
    }

    @Test
    void duplicateCheckIgnoresTheEvidenceColumn() {
        String sql = jobSql.duplicateKeys(TestJobs.estModelMapping()).sql();
        assertThat(sql).contains("dup_key").doesNotContain("COUNT(DISTINCT s.\"emp__employee_id\"");
    }

    @Test
    void filtersOfJoinedSourcesStayInTheirCteAndDriverFiltersApplyAfterTheJoin() {
        var load = jobSql.load(TestJobs.estModelMapping());
        assertThat(load.sql())
                .contains("UPPER(TRIM(t.\"employee_status\"::text)) = :f0_employee_status")
                .contains("AND UPPER(TRIM(s.\"model__is_active\"::text)) = :f3_is_active");
        assertThat(load.params()).containsEntry("f0_employee_status", "A").containsEntry("f3_is_active", "TRUE");
    }

    @Test
    void syncDeactivatesRowsTheRunDidNotWrite() {
        var deactivate = jobSql.deactivateMissingRows(TestJobs.estModelMapping().job(), "run-1");
        assertThat(deactivate.sql()).contains("UPDATE \"aur_map_test\".\"est_model_mapping\" SET \"is_active\" = FALSE")
                .contains("\"transformation_id\" IS DISTINCT FROM :transformationId");
        assertThat(deactivate.params()).containsEntry("transformationId", "run-1");
    }

    @Test
    void unknownTransformIsAConfigError() {
        JobDefinition definition = TestJobs.estModelMapping();
        ColumnConfig model = definition.columns().get(1);
        model.setTransform("REVERSE");
        assertThatThrownBy(() -> jobSql.load(definition)).isInstanceOf(TransformationException.class)
                .hasMessageContaining("REVERSE");
    }

    @Test
    void smallStatementsUseTheConfiguredTables() {
        var job = TestJobs.estModelMapping().job();
        assertThat(jobSql.activeRowCount(job).sql())
                .isEqualTo("SELECT COUNT(*) FROM \"aur_map_test\".\"est_model_mapping\" WHERE \"is_active\"");
        assertThat(jobSql.clearTarget(job).sql()).isEqualTo("DELETE FROM \"aur_map_test\".\"est_model_mapping\"");
        assertThat(jobSql.latestSnapshot(TestJobs.estModelMapping().sources().get(2)).sql())
                .isEqualTo("SELECT MAX(t.\"as_of_date\")::text FROM \"audit_foundational\".\"archer_or_employee_mapping_g\" t");
        assertThat(JobSql.LOCK_SQL).contains("pg_try_advisory_xact_lock");
    }

    @Test
    void rejectedRowsAreTheRowsWithABlankKey() {
        assertThat(jobSql.rejectedRows(TestJobs.estModelMapping()).sql())
                .contains("WHERE NOT ((NULLIF(TRIM(s.\"est__est_business_func_id\"::text), '') IS NOT NULL");
    }

    @Test
    void handlerJobsGetTheFilteredSourceRowsAsSrc() {
        String sql = jobSql.sourceRows(TestJobs.aeAttributeLoad()).sql();
        assertThat(sql).startsWith("WITH src_ae_attr AS (SELECT t.* FROM \"aur_shared_foundational\".\"msi_ae_attributes_g\" t")
                .contains("TRIM(s.\"ae_attr__label_names\"::text) AS \"label_names\"")
                .contains("src AS (");
    }
}
