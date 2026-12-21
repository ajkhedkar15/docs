package com.ss.corp.map.trans.v2.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.engine.JobRunner;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.RunResult;
import com.ss.corp.map.trans.v2.model.RunResult.Sample;
import com.ss.corp.map.trans.v2.sql.JobSql;

/** Starting runs: one job, a batch in dependency order, a dry run. Background work runs at once in these tests. */
class TransformationJobServiceV2Test {

    private final TransformationConfigServiceV2 config = mock(TransformationConfigServiceV2.class);
    private final TransformationAuditServiceV2 audit = mock(TransformationAuditServiceV2.class);
    private final JobRunner runner = mock(JobRunner.class);
    private final TransformationJobServiceV2 service =
            new TransformationJobServiceV2(config, audit, runner, new JobSql(), new RunNow());
    private final JobDefinition mapping = TestJobs.estModelMapping();
    private final JobConfig master = TestJobs.job("EST_MASTER_LOAD", "MASTER", "est_master", "FULL_RELOAD", "id");

    @BeforeEach
    void setUp() {
        when(config.getJob("EST_MODEL_MAPPING")).thenReturn(mapping.job());
        when(config.loadDefinition(anyString())).thenReturn(mapping);
        when(audit.start(any())).thenReturn("run-1");
        when(runner.run(any(), anyString(), eq(false))).thenReturn(result());
    }

    @Test
    void startJobOpensTheAuditRowRunsAndClosesItAsSuccess() {
        assertThat(service.startJob("EST_MODEL_MAPPING").tranId()).isEqualTo("run-1");
        verify(runner).run(mapping, "run-1", false);
        verify(audit).success(eq("run-1"), any());
    }

    @Test
    void failedRunIsAuditedAsFailure() {
        RuntimeException boom = new IllegalStateException("boom");
        when(runner.run(any(), anyString(), eq(false))).thenThrow(boom);
        service.startJob("EST_MODEL_MAPPING");
        verify(audit).failure("run-1", boom);
        verify(audit, never()).success(anyString(), any());
    }

    @Test
    void excludedJobIsRefusedBeforeAnythingStarts() {
        when(config.isExcluded("EST_MODEL_MAPPING")).thenReturn(true);
        assertThatThrownBy(() -> service.startJob("EST_MODEL_MAPPING")).isInstanceOf(TransformationException.class)
                .hasMessageContaining("excluded-jobs");
        verifyNoInteractions(audit, runner);
    }

    @Test
    void batchSkipsAJobWhoseDependencyFailedInTheSameBatch() {
        List<JobConfig> batch = List.of(master, mapping.job());
        when(config.findRunnableJobs("ALL")).thenReturn(batch);
        when(config.sortByDependencies(batch)).thenReturn(batch);
        when(config.dependenciesOf("EST_MODEL_MAPPING")).thenReturn(List.of("EST_MASTER_LOAD"));
        JobDefinition failingMaster = TestJobs.aeAttributeLoad();
        when(config.loadDefinition("EST_MASTER_LOAD")).thenReturn(failingMaster);
        when(runner.run(eq(failingMaster), anyString(), eq(false))).thenThrow(new IllegalStateException());

        assertThat(service.startBatch("ALL").jobOrder()).containsExactly("EST_MASTER_LOAD", "EST_MODEL_MAPPING");
        verify(audit).skipped(mapping.job(), "dependency EST_MASTER_LOAD did not succeed");
        verify(runner, never()).run(eq(mapping), anyString(), eq(false));
    }

    @Test
    void batchRefusesAJobCodeAsJobType() {
        assertThatThrownBy(() -> service.startBatch("EST_LE_MAPPING")).isInstanceOf(TransformationException.class)
                .hasMessageContaining("jobType must be MASTER, MAPPING or ALL")
                .hasMessageContaining("/jobs/EST_LE_MAPPING/run");
        verifyNoInteractions(runner);
    }

    @Test
    void dependencyOutsideTheBatchMustHaveSucceededLastTime() {
        when(config.findRunnableJobs("MAPPING")).thenReturn(List.of(mapping.job()));
        when(config.sortByDependencies(any())).thenReturn(List.of(mapping.job()));
        when(config.dependenciesOf("EST_MODEL_MAPPING")).thenReturn(List.of("MODEL_MASTER_LOAD"));
        when(audit.lastRunSucceeded("MODEL_MASTER_LOAD")).thenReturn(true);
        service.startBatch("MAPPING");
        verify(runner).run(mapping, "run-1", false);
    }

    @Test
    void dryRunRollsBackAndWritesNoAudit() {
        when(runner.run(mapping, "dry-run", true)).thenReturn(result());
        assertThat(service.dryRun("EST_MODEL_MAPPING").inserted()).isEqualTo(1);
        verifyNoInteractions(audit);
    }

    @Test
    void previewShowsThePreviewQueryAndTheLoad() {
        assertThat(service.previewSql("EST_MODEL_MAPPING")).hasSize(2)
                .last().satisfies(load -> assertThat(load.sql()).contains("INSERT INTO \"aur_map_test\".\"est_model_mapping\""));
    }

    private static RunResult result() {
        return new RunResult(0, 1, 0, 0, 0, 0, 0, Map.of(), Sample.none(), Sample.none(), new java.util.ArrayList<>(),
                new java.util.ArrayList<>(), false);
    }

    /** Runs submitted work at once, so a test can check the outcome straight after the call. */
    private static final class RunNow extends AbstractExecutorService {
        @Override public void execute(Runnable command) { command.run(); }
        @Override public void shutdown() { }
        @Override public List<Runnable> shutdownNow() { return List.of(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
    }
}
