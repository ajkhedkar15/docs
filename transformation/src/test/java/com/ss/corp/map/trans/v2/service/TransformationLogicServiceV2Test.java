package com.ss.corp.map.trans.v2.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.ss.corp.map.trans.v2.entity.ColumnConfig;
import com.ss.corp.map.trans.v2.entity.FilterConfig;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.JoinCondition;
import com.ss.corp.map.trans.v2.entity.JoinConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.handler.JobHandlerRegistry;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.JobLogic;

/** Checks the plain-English logic built for the demo LEGAL_ENTITY_MASTER_LOAD job. No database needed. */
class TransformationLogicServiceV2Test {

    private final TransformationLogicServiceV2 service =
            new TransformationLogicServiceV2(null, new JobHandlerRegistry(List.of()));

    @Test
    void fullReloadJobHasClearStepAndNoDeactivate() {
        JobLogic logic = service.describe(legalEntityJob("FULL_RELOAD"), List.of());
        assertThat(logic.target()).isEqualTo("aur_map_test.legal_entity_master");
        assertThat(logic.joins().getFirst().on())
                .containsExactly("LE.oracle_internal_number = MSI_LE.legal_entity_code (compared as trimmed text)");
        assertThat(logic.filters()).containsExactly("LE.company_status = 'ACTIVE' (ignoring case)");
        assertThat(logic.columns().getFirst().rule()).isEqualTo("trimmed");
        assertThat(logic.steps()).hasSize(8)
                .anyMatch(step -> step.startsWith("6. Delete all rows in aur_map_test.legal_entity_master"))
                .noneMatch(step -> step.contains("inactive"));
    }

    @Test
    void syncJobDeactivatesAndShowsMissingHandler() {
        JobDefinition definition = legalEntityJob("SYNC");
        definition.job().setHandlerKey("LE_PARENT_CHILD");
        JobLogic logic = service.describe(definition, List.of("EST_MASTER_LOAD"));
        assertThat(logic.dependsOn()).containsExactly("EST_MASTER_LOAD");
        assertThat(logic.steps()).noneMatch(step -> step.contains("Delete all rows"))
                .anyMatch(step -> step.contains("that this run did not load as inactive"))
                .last().asString().contains("LE_PARENT_CHILD is configured but has no V2 handler yet");
    }

    @Test
    void jobWithoutFiltersOrJoinsSkipsThoseSteps() {
        JobDefinition full = legalEntityJob("UPSERT");
        JobDefinition plain = new JobDefinition(full.job(), List.of(full.sources().getFirst()),
                List.of(full.columns().getFirst()), List.of(), List.of(), List.of());
        List<String> steps = service.describe(plain, List.of()).steps();
        assertThat(steps).noneMatch(step -> step.contains("Keep only rows") || step.contains("Join "));
        assertThat(steps.get(2)).startsWith("3. Skip rows with a blank le_code");
    }

    @Test
    void mappingJobExplainsListJoinsFormatsAndEvidence() {
        JobLogic logic = service.describe(com.ss.corp.map.trans.v2.TestJobs.estModelMapping(), List.of("MODEL_MASTER_LOAD"));
        assertThat(logic.joins().get(1).on().getFirst())
                .contains("model_owners").contains("FIRST_ONLY").contains("FIRST_LAST").contains("any shared value matches");
        assertThat(logic.columns()).anyMatch(column -> column.target().equals("evidence")
                && column.rule().contains("\"count\""));
    }

    /** LEGAL_ENTITY_MASTER_LOAD as seeded in demo/03_sample_config_and_data.sql (shortened to 3 columns). */
    private static JobDefinition legalEntityJob(String loadMode) {
        JobConfig job = new JobConfig();
        job.setJobCode("LEGAL_ENTITY_MASTER_LOAD");
        job.setJobType("MASTER");
        job.setTargetSchema("aur_map_test");
        job.setTargetTable("legal_entity_master");
        job.setBusinessKeyColumns(new String[] {"le_code"});
        job.setLoadMode(loadMode);
        return new JobDefinition(job,
                List.of(source("LE", "DRIVER", "archer_legal_entities_g"),
                        source("MSI_LE", "JOINED", "msi_ref_legal_entity_details_g")),
                List.of(column("LE", "oracle_internal_number", "le_code", "TRIM"),
                        column("LE", "child_legal_entities", "le_has_child", "NOT_BLANK"),
                        column("MSI_LE", "key", "le_key", "NULLIF_EMPTY")),
                List.of(filter()), List.of(join()), List.of(condition()));
    }

    private static SourceConfig source(String alias, String role, String table) {
        SourceConfig source = new SourceConfig();
        source.setAlias(alias);
        source.setRole(role);
        source.setSourceSchema("audit_foundational_v1");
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
        filter.setFilterValues(new String[] {"ACTIVE"});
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
