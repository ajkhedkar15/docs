package com.ss.corp.map.trans.v2.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.entity.AuditRecord;
import com.ss.corp.map.trans.v2.entity.ErrorRecord;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.exception.TransformationException.Type;
import com.ss.corp.map.trans.v2.model.RunResult;
import com.ss.corp.map.trans.v2.model.RunResult.HandlerError;
import com.ss.corp.map.trans.v2.model.RunResult.RejectedRow;
import com.ss.corp.map.trans.v2.model.RunResult.Sample;
import com.ss.corp.map.trans.v2.repository.AuditRecordRepository;
import com.ss.corp.map.trans.v2.repository.ErrorRecordRepository;

/** The audit row of a run and its error rows. Repositories are mocked; saved audit rows are kept in a map. */
class TransformationAuditServiceV2Test {

    private final AuditRecordRepository audits = mock(AuditRecordRepository.class);
    private final ErrorRecordRepository errors = mock(ErrorRecordRepository.class);
    private final Map<String, AuditRecord> saved = new HashMap<>();
    private final TransformationAuditServiceV2 service = new TransformationAuditServiceV2(audits, errors, new ObjectMapper());
    private final JobConfig job = TestJobs.job("EST_MODEL_MAPPING", "MAPPING", "est_model_mapping", "SYNC", "id");

    @BeforeEach
    void setUp() {
        when(audits.save(any())).thenAnswer(call -> {
            AuditRecord audit = call.getArgument(0);
            saved.put(audit.getTranId(), audit);
            return audit;
        });
        when(audits.findById(any())).thenAnswer(call -> Optional.ofNullable(saved.get(call.<String>getArgument(0))));
    }

    @Test
    void startOpensARunningRow() {
        AuditRecord audit = saved.get(service.start(job));
        assertThat(audit.getStatus()).isEqualTo("RUNNING");
        assertThat(audit.getJobCode()).isEqualTo("EST_MODEL_MAPPING");
        assertThat(audit.getTranType()).isEqualTo("ATTRIBUTE_TRANSFORM_EST_MODEL_MAPPING");
        assertThat(audit.getConfigVersion()).isEqualTo(1);
    }

    @Test
    void successSavesTheCountsAndOneErrorRowPerProblem() {
        String tranId = service.start(job);
        service.success(tranId, result(List.of("handler x: done")));
        AuditRecord audit = saved.get(tranId);
        assertThat(audit.getStatus()).isEqualTo("SUCCESS");
        assertThat(audit.getInsertedCount()).isEqualTo(1);
        assertThat(audit.getDeactivatedCount()).isEqualTo(3);
        assertThat(audit.getRejectedCount()).isEqualTo(1);
        assertThat(audit.getDetails()).contains("handler x: done");
        assertThat(audit.getCompletedOn()).isNotNull();
        assertThat(savedErrorTypes()).containsExactly("MISSING_KEY", "DUPLICATE_KEY", "UNMATCHED");
    }

    @Test
    void errorRowsThatCannotBeSavedOnlyAddAWarning() {
        when(errors.saveAll(anyList())).thenThrow(new IllegalStateException("table missing"));
        String tranId = service.start(job);
        service.success(tranId, result(new ArrayList<>()));
        assertThat(saved.get(tranId).getStatus()).isEqualTo("SUCCESS");
        assertThat(saved.get(tranId).getDetails()).contains("3 error row(s) could not be saved");
    }

    @Test
    void safetyCheckFailureIsAFailedRunWithAnErrorRow() {
        String tranId = service.start(job);
        service.failure(tranId, new TransformationException(Type.FEED_INCOMPLETE, "0 rows; previous data kept"));
        assertThat(saved.get(tranId).getStatus()).isEqualTo("FAILED");
        assertThat(saved.get(tranId).getDetails()).contains("previous data kept");
        assertThat(savedErrorTypes()).containsExactly("FEED_INCOMPLETE");
    }

    @Test
    void otherFailuresHaveNoErrorRow() {
        String tranId = service.start(job);
        service.failure(tranId, new IllegalStateException());
        assertThat(saved.get(tranId).getDetails()).contains("IllegalStateException");
        verify(errors, never()).saveAll(anyList());
    }

    @Test
    void skippedJobIsAFailedRunWithTheReason() {
        String tranId = service.skipped(job, "dependency EST_MASTER_LOAD did not succeed");
        assertThat(saved.get(tranId).getStatus()).isEqualTo("FAILED");
        assertThat(saved.get(tranId).getDetails()).contains("Skipped: dependency EST_MASTER_LOAD");
    }

    @Test
    void lastRunSucceededReadsTheNewestRun() {
        AuditRecord last = new AuditRecord();
        last.setStatus("SUCCESS");
        when(audits.findFirstByJobCodeOrderByStartedOnDesc("A")).thenReturn(Optional.of(last));
        when(audits.findFirstByJobCodeOrderByStartedOnDesc("B")).thenReturn(Optional.empty());
        assertThat(service.lastRunSucceeded("A")).isTrue();
        assertThat(service.lastRunSucceeded("B")).isFalse();
    }

    @Test
    void unknownRunIsAConfigError() {
        assertThatThrownBy(() -> service.get("nope")).hasMessage("Run nope does not exist");
    }

    /** A run with 1 rejected row, 1 duplicate key and 1 handler error. */
    private static RunResult result(List<String> warnings) {
        return new RunResult(10, 1, 2, 7, 0, 3, 0, Map.of("emp", "2026-12-07"), new Sample<>(1, List.of("9001|M1")),
                new Sample<>(1, List.of(new RejectedRow("|M1", "{}"))), warnings,
                List.of(new HandlerError("UNMATCHED", "k", "d")), false);
    }

    @SuppressWarnings("unchecked")
    private List<String> savedErrorTypes() {
        ArgumentCaptor<List<ErrorRecord>> rows = ArgumentCaptor.forClass(List.class);
        verify(errors).saveAll(rows.capture());
        return rows.getValue().stream().map(ErrorRecord::getErrorType).toList();
    }
}
