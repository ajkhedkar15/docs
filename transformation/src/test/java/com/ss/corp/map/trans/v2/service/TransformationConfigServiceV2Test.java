package com.ss.corp.map.trans.v2.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.JobDependency;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.repository.ColumnConfigRepository;
import com.ss.corp.map.trans.v2.repository.FilterConfigRepository;
import com.ss.corp.map.trans.v2.repository.JobConfigRepository;
import com.ss.corp.map.trans.v2.repository.JobDependencyRepository;
import com.ss.corp.map.trans.v2.repository.JoinConditionRepository;
import com.ss.corp.map.trans.v2.repository.JoinConfigRepository;
import com.ss.corp.map.trans.v2.repository.SourceConfigRepository;

/** Reading config: one job's definition, which jobs may run, and the order they run in. Repositories are mocked. */
class TransformationConfigServiceV2Test {

    private final JobConfigRepository jobs = mock(JobConfigRepository.class);
    private final SourceConfigRepository sources = mock(SourceConfigRepository.class);
    private final ColumnConfigRepository columns = mock(ColumnConfigRepository.class);
    private final FilterConfigRepository filters = mock(FilterConfigRepository.class);
    private final JoinConfigRepository joins = mock(JoinConfigRepository.class);
    private final JoinConditionRepository conditions = mock(JoinConditionRepository.class);
    private final JobDependencyRepository dependencies = mock(JobDependencyRepository.class);
    private TransformationConfigServiceV2 service;

    @BeforeEach
    void setUp() {
        service = new TransformationConfigServiceV2(jobs, sources, columns, filters, joins, conditions, dependencies);
        ReflectionTestUtils.setField(service, "excludedJobs", Set.of("OLD_JOB"));
        when(dependencies.findByJobCode(anyString())).thenReturn(List.of());
    }

    @Test
    void unknownJobIsAConfigError() {
        when(jobs.findById("NOPE")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getJob("NOPE")).isInstanceOf(TransformationException.class)
                .hasMessage("Job NOPE does not exist");
    }

    @Test
    void definitionHasEveryConfigRowOfTheJob() {
        JobDefinition sample = TestJobs.estModelMapping();
        when(jobs.findById("EST_MODEL_MAPPING")).thenReturn(Optional.of(sample.job()));
        when(sources.findByJobCodeAndEnabledTrueOrderById("EST_MODEL_MAPPING")).thenReturn(sample.sources());
        when(columns.findByJobCodeOrderById("EST_MODEL_MAPPING")).thenReturn(sample.columns());
        when(filters.findByJobCodeOrderById("EST_MODEL_MAPPING")).thenReturn(sample.filters());
        when(joins.findByJobCodeOrderByJoinOrdinal("EST_MODEL_MAPPING")).thenReturn(sample.joins());
        when(conditions.findByJoinIdInOrderByJoinIdAscIdAsc(List.of(1L, 2L, 3L))).thenReturn(sample.joinConditions());

        JobDefinition definition = service.loadDefinition("EST_MODEL_MAPPING");
        assertThat(definition.sources()).hasSize(4);
        assertThat(definition.columns()).hasSize(3);
        assertThat(definition.filters()).hasSize(3);
        assertThat(definition.joins()).hasSize(3);
        assertThat(definition.joinConditions()).hasSize(3);
    }

    @Test
    void jobWithoutJoinsDoesNotReadJoinConditions() {
        when(jobs.findById("AE_ATTRIBUTE_LOAD")).thenReturn(Optional.of(TestJobs.aeAttributeLoad().job()));
        assertThat(service.loadDefinition("AE_ATTRIBUTE_LOAD").joinConditions()).isEmpty();
        verify(conditions, never()).findByJoinIdInOrderByJoinIdAscIdAsc(any());
    }

    @Test
    void runnableJobsAreEnabledAndNotExcluded() {
        JobConfig master = TestJobs.job("EST_MASTER_LOAD", "MASTER", "est_master", "FULL_RELOAD", "id");
        JobConfig old = TestJobs.job("OLD_JOB", "MASTER", "old", "SYNC", "id");
        when(jobs.findByJobTypeAndEnabledTrueOrderByJobCode("MASTER")).thenReturn(List.of(master, old));
        when(jobs.findByEnabledTrueOrderByJobCode()).thenReturn(List.of(master));
        assertThat(service.findRunnableJobs("master")).containsExactly(master);
        assertThat(service.findRunnableJobs("ALL")).containsExactly(master);
        assertThat(service.isExcluded("OLD_JOB")).isTrue();
    }

    @Test
    void jobsRunAfterTheJobsTheyDependOnAndMastersFirst() {
        JobConfig mapping = TestJobs.job("EST_LE_MAPPING", "MAPPING", "m", "SYNC", "id");
        JobConfig est = TestJobs.job("EST_MASTER_LOAD", "MASTER", "e", "FULL_RELOAD", "id");
        JobConfig le = TestJobs.job("LEGAL_ENTITY_MASTER_LOAD", "MASTER", "l", "FULL_RELOAD", "id");
        JobConfig parentChild = TestJobs.job("LE_PARENT_CHILD_MAPPING", "MAPPING", "p", "HANDLER", "id");
        dependsOn("EST_LE_MAPPING", "EST_MASTER_LOAD", "LEGAL_ENTITY_MASTER_LOAD");
        dependsOn("LE_PARENT_CHILD_MAPPING", "LEGAL_ENTITY_MASTER_LOAD");
        assertThat(service.sortByDependencies(List.of(mapping, parentChild, le, est))).extracting(JobConfig::getJobCode)
                .containsExactly("LEGAL_ENTITY_MASTER_LOAD", "EST_MASTER_LOAD", "EST_LE_MAPPING", "LE_PARENT_CHILD_MAPPING");
    }

    @Test
    void dependencyOutsideTheListDoesNotBlockTheOrder() {
        JobConfig mapping = TestJobs.job("EST_LE_MAPPING", "MAPPING", "m", "SYNC", "id");
        dependsOn("EST_LE_MAPPING", "EST_MASTER_LOAD");
        assertThat(service.sortByDependencies(List.of(mapping))).containsExactly(mapping);
    }

    @Test
    void dependencyCycleIsAConfigError() {
        JobConfig a = TestJobs.job("A", "MAPPING", "a", "SYNC", "id");
        JobConfig b = TestJobs.job("B", "MAPPING", "b", "SYNC", "id");
        dependsOn("A", "B");
        dependsOn("B", "A");
        assertThatThrownBy(() -> service.sortByDependencies(List.of(a, b))).hasMessageContaining("Dependency cycle");
    }

    private void dependsOn(String job, String... parents) {
        List<JobDependency> rows = java.util.Arrays.stream(parents).map(parent -> {
            JobDependency row = new JobDependency();
            row.setJobCode(job);
            row.setDependsOnJobCode(parent);
            return row;
        }).toList();
        when(dependencies.findByJobCode(job)).thenReturn(rows);
        assertThat(service.dependenciesOf(job)).containsExactly(parents);
    }
}
