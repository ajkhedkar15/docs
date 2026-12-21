package com.ss.corp.map.trans.v2.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;

/** The helpers on JobDefinition that the engine and the handlers rely on. */
class JobDefinitionTest {

    @Test
    void driverAndSourcesInJoinOrder() {
        JobDefinition mapping = TestJobs.estModelMapping();
        assertThat(mapping.driver().getAlias()).isEqualTo("MODEL");
        assertThat(mapping.sourcesInJoinOrder()).extracting(SourceConfig::getAlias)
                .containsExactly("MODEL", "RMG", "EMP", "EST");
        assertThat(mapping.conditionsOf(mapping.joins().get(1))).hasSize(1);
    }

    @Test
    void keyColumnsFollowTheJobsBusinessKey() {
        assertThat(TestJobs.estModelMapping().keyColumns()).extracting("targetColumn")
                .containsExactly("business_function_id", "model_id");
    }

    @Test
    void referenceSourceIsTheOneJoinedSourceWithoutAJoin() {
        assertThat(TestJobs.aeAttributeLoad().referenceSource().getSourceTable()).isEqualTo("auditable_entity");
    }

    @Test
    void referenceSourceMustBeExactlyOne() {
        JobDefinition mapping = TestJobs.estModelMapping();          // every JOINED source has a join
        assertThatThrownBy(mapping::referenceSource).isInstanceOf(TransformationException.class)
                .hasMessageContaining("found 0");
        JobDefinition ae = TestJobs.aeAttributeLoad();
        List<SourceConfig> two = new ArrayList<>(ae.sources());
        two.add(TestJobs.source("AE2", "JOINED", "x", "y", "ALL_ROWS", null, null));
        JobDefinition twoLookups = new JobDefinition(ae.job(), two, ae.columns(), ae.filters(), ae.joins(),
                ae.joinConditions());
        assertThatThrownBy(twoLookups::referenceSource).hasMessageContaining("found 2");
    }

    @Test
    void aliasesAreCaseInsensitive() {
        assertThat(JobDefinition.alias(" Emp ")).isEqualTo(JobDefinition.alias("EMP"));
    }
}
