package com.ss.corp.map.trans.v2.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.exception.TransformationException.Type;
import com.ss.corp.map.trans.v2.handler.HandlerResult;
import com.ss.corp.map.trans.v2.handler.JobHandler;
import com.ss.corp.map.trans.v2.handler.JobHandlerRegistry;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.RunResult;
import com.ss.corp.map.trans.v2.model.RunResult.HandlerError;
import com.ss.corp.map.trans.v2.sql.JobSql;

/** The 10 steps of a run, with the database mocked: which steps run for each load_mode, and when a run stops. */
class JobRunnerTest {

    private NamedParameterJdbcTemplate jdbc;
    private PlatformTransactionManager transactions;
    private SimpleTransactionStatus status;
    private JobHandler handler;
    private JobRunner runner;
    private JobDefinition mapping;

    @BeforeEach
    void setUp() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        transactions = mock(PlatformTransactionManager.class);
        status = new SimpleTransactionStatus();
        when(transactions.getTransaction(any())).thenReturn(status);
        handler = mock(JobHandler.class);
        when(handler.key()).thenReturn("my_rule");
        runner = new JobRunner(new JobSql(), new JobHandlerRegistry(List.of(handler)), jdbc, transactions);
        mapping = TestJobs.estModelMapping();

        when(jdbc.queryForObject(eq(JobSql.LOCK_SQL), any(MapSqlParameterSource.class), eq(Boolean.class)))
                .thenReturn(true);                                                            // 1. lock
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*)"), anyMap(), eq(Integer.class))).thenReturn(10); // 2.
        when(jdbc.queryForObject(startsWith("SELECT MAX("), anyMap(), eq(String.class))).thenReturn("2026-12-07"); // 3.
        when(jdbc.queryForList(anyString(), anyMap())).thenReturn(List.of());                // 4, 5. none
        loadReturns(1, 2, 7, 1);                                                              // 7. 10 rows loaded
        when(jdbc.update(startsWith("UPDATE"), anyMap())).thenReturn(3);                      // 9. 3 deactivated
        when(jdbc.update(startsWith("DELETE"), anyMap())).thenReturn(10);                     // 6. 10 deleted
    }

    @Test
    void syncRunLoadsThenDeactivatesWhatItDidNotWrite() {
        RunResult result = runner.run(mapping, "run-1", false);
        assertThat(result.existingRows()).isEqualTo(10);
        assertThat(result.inserted()).isEqualTo(1);
        assertThat(result.updated()).isEqualTo(2);
        assertThat(result.unchanged()).isEqualTo(7);
        assertThat(result.reactivated()).isEqualTo(1);
        assertThat(result.deactivated()).isEqualTo(3);
        assertThat(result.snapshots()).containsEntry("emp", "2026-12-07");
        verify(jdbc, never()).update(startsWith("DELETE"), anyMap());
        verify(transactions).commit(status);
        assertThat(status.isRollbackOnly()).isFalse();
    }

    @Test
    void theLoadIsStampedWithTheRunId() {
        runner.run(mapping, "run-1", false);
        verify(jdbc).queryForMap(contains("INSERT INTO \"aur_map_test\".\"est_model_mapping\""),
                org.mockito.ArgumentMatchers.<MapSqlParameterSource>argThat(
                        params -> "run-1".equals(params.getValue(JobSql.TRAN_ID_PARAM))));
    }

    @Test
    void fullReloadDeletesFirstAndNeverDeactivates() {
        mapping.job().setLoadMode("FULL_RELOAD");
        RunResult result = runner.run(mapping, "run-1", false);
        assertThat(result.deleted()).isEqualTo(10);
        assertThat(result.deactivated()).isZero();
        verify(jdbc).update(eq("DELETE FROM \"aur_map_test\".\"est_model_mapping\""), anyMap());
        verify(jdbc, never()).update(startsWith("UPDATE"), anyMap());
    }

    @Test
    void upsertNeitherDeletesNorDeactivates() {
        mapping.job().setLoadMode("UPSERT");
        runner.run(mapping, "run-1", false);
        verify(jdbc, never()).update(anyString(), anyMap());
    }

    @Test
    void dryRunDoesEveryStepThenRollsBack() {
        RunResult result = runner.run(mapping, "dry-run", true);
        assertThat(result.dryRun()).isTrue();
        assertThat(status.isRollbackOnly()).isTrue();
    }

    @Test
    void secondRunOfTheSameJobFailsFast() {
        when(jdbc.queryForObject(eq(JobSql.LOCK_SQL), any(MapSqlParameterSource.class), eq(Boolean.class)))
                .thenReturn(false);
        assertThatThrownBy(() -> runner.run(mapping, "run-2", false))
                .isInstanceOfSatisfying(TransformationException.class, e -> assertThat(e.getType()).isEqualTo(Type.ALREADY_RUNNING));
        verify(jdbc, never()).queryForMap(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void emptyFeedKeepsThePreviousData() {
        loadReturns(0, 0, 0, 0);
        assertThatThrownBy(() -> runner.run(mapping, "run-1", false))
                .isInstanceOfSatisfying(TransformationException.class, e -> assertThat(e.getType()).isEqualTo(Type.FEED_INCOMPLETE))
                .hasMessageContaining("previous data kept");
        verify(jdbc, never()).update(startsWith("UPDATE"), anyMap());
    }

    @Test
    void tooBigADropStopsTheRun() {
        mapping.job().setMaxDropPercent(new BigDecimal("20"));
        loadReturns(0, 0, 5, 0);                                     // 10 -> 5 = 50% drop
        assertThatThrownBy(() -> runner.run(mapping, "run-1", false))
                .isInstanceOfSatisfying(TransformationException.class, e -> assertThat(e.getType()).isEqualTo(Type.VOLUME_CHANGE));
    }

    @Test
    void tooFewRowsStopsTheRun() {
        mapping.job().setMinRowCount(100);
        assertThatThrownBy(() -> runner.run(mapping, "run-1", false)).hasMessageContaining("below min_row_count 100");
    }

    @Test
    void emptyDriverStopsTheRun() {
        mapping.sources().getFirst().setLatestMode("COMPLETE_SNAPSHOT");
        mapping.sources().getFirst().setSnapshotColumn("as_of_date");
        when(jdbc.queryForObject(contains("\"model_master\""), anyMap(), eq(String.class))).thenReturn(null);
        assertThatThrownBy(() -> runner.run(mapping, "run-1", false)).hasMessageContaining("Driver source model is empty");
    }

    @Test
    void duplicateKeysAreReportedNotFatal() {
        when(jdbc.queryForList(contains("dup_key"), anyMap()))
                .thenReturn(List.of(Map.of("dup_key", "9001|M1", "total", 1)));
        RunResult result = runner.run(mapping, "run-1", false);
        assertThat(result.duplicateKeys().total()).isEqualTo(1);
        assertThat(result.duplicateKeys().rows()).containsExactly("9001|M1");
    }

    @Test
    void blankKeysAreReportedAsRejectedRows() {
        when(jdbc.queryForList(contains("AS source_row"), anyMap()))
                .thenReturn(List.of(Map.of("business_key", "|M1", "source_row", "{}", "total", 1)));
        assertThat(runner.run(mapping, "run-1", false).rejectedRows().total()).isEqualTo(1);
    }

    @Test
    void handlerJobOnlyChecksTheSourceAndLetsTheHandlerWrite() {
        mapping.job().setLoadMode("HANDLER");
        mapping.job().setHandlerKey("my_rule");
        when(handler.afterLoad(mapping, "run-1")).thenReturn(new HandlerResult("tags=5",
                List.of(new HandlerError("UNMATCHED", "k", "d")), 2, 1, 2, 1));
        RunResult result = runner.run(mapping, "run-1", false);
        assertThat(result.inserted()).isEqualTo(2);
        assertThat(result.deactivated()).isEqualTo(1);
        assertThat(result.warnings()).containsExactly("handler my_rule: tags=5");
        assertThat(result.handlerErrors()).hasSize(1);
        verify(jdbc, never()).queryForMap(anyString(), any(MapSqlParameterSource.class));   // no engine load
        verify(jdbc, never()).queryForObject(startsWith("SELECT COUNT(*)"), anyMap(), eq(Integer.class));
    }

    @Test
    void handlerJobWithoutAHandlerIsAConfigError() {
        mapping.job().setLoadMode("HANDLER");
        mapping.job().setHandlerKey("missing");
        assertThatThrownBy(() -> runner.run(mapping, "run-1", false))
                .isInstanceOfSatisfying(TransformationException.class, e -> assertThat(e.getType()).isEqualTo(Type.CONFIG));
    }

    @Test
    void handlerRunsAfterTheLoadOfANormalJob() {
        mapping.job().setHandlerKey("my_rule");
        when(handler.afterLoad(mapping, "run-1")).thenReturn(new HandlerResult("done", List.of()));
        assertThat(runner.run(mapping, "run-1", false).warnings()).containsExactly("handler my_rule: done");
    }

    @Test
    void handlerKeyWithoutAHandlerIsOnlyAWarningForANormalJob() {
        mapping.job().setHandlerKey("old_java_handler");
        assertThat(runner.run(mapping, "run-1", false).warnings())
                .containsExactly("handler_key old_java_handler has no V2 handler yet; only the SQL load was done");
    }

    /** What the load statement returns. */
    private void loadReturns(int inserted, int updated, int unchanged, int reactivated) {
        when(jdbc.queryForMap(anyString(), any(MapSqlParameterSource.class))).thenReturn(Map.of(
                "inserted_count", inserted, "updated_count", updated, "unchanged_count", unchanged,
                "reactivated_count", reactivated));
    }
}
