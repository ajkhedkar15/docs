package com.ss.corp.map.trans.v2.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ss.corp.map.trans.v2.entity.AuditRecord;
import com.ss.corp.map.trans.v2.entity.ErrorRecord;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.model.RunResult;
import com.ss.corp.map.trans.v2.repository.AuditRecordRepository;
import com.ss.corp.map.trans.v2.repository.ErrorRecordRepository;

import lombok.RequiredArgsConstructor;

/**
 * Writes transformation_audit (one row per run) and transformation_error (rejected rows, duplicate keys, failures).
 * Each method commits on its own, so the audit survives even when the run itself is rolled back.
 */
@Service
@RequiredArgsConstructor
public class TransformationAuditServiceV2 {

    private final AuditRecordRepository audits;
    private final ErrorRecordRepository errors;
    private final ObjectMapper json;

    /** Creates the RUNNING audit row for a new run and returns its tran_id. */
    @Transactional
    public String start(JobConfig job) {
        AuditRecord audit = new AuditRecord();
        audit.setTranId(UUID.randomUUID().toString());
        audit.setTranType("ATTRIBUTE_TRANSFORM_" + job.getEntityType());
        audit.setJobCode(job.getJobCode());
        audit.setStatus("RUNNING");
        audit.setStartedOn(LocalDateTime.now());
        audit.setDetails("[]");
        audit.setConfigVersion(job.getConfigVersion());
        return audits.save(audit).getTranId();
    }

    /** Marks the run SUCCESS with its counts, and records rejected rows and duplicate keys as error rows. */
    @Transactional
    public void success(String tranId, RunResult result) {
        AuditRecord audit = get(tranId);
        audit.setStatus("SUCCESS");
        audit.setSuccessCount(result.loaded());
        audit.setFailedCount(result.rejectedRows().total());
        audit.setInsertedCount(result.inserted());
        audit.setUpdatedCount(result.updated());
        audit.setUnchangedCount(result.unchanged());
        audit.setDeactivatedCount(result.deactivated());
        audit.setRejectedCount(result.rejectedRows().total());
        audit.setSnapshotInfo(toJson(result.snapshots()));
        audit.setDetails(toJson(result.warnings().stream().map(w -> Map.of("warning", w)).toList()));
        complete(audit);
        saveErrors(tranId, audit.getJobCode(), result);
    }

    /** Marks the run FAILED with the reason. Safety-check failures also get an error row. */
    @Transactional
    public void failure(String tranId, Exception exception) {
        AuditRecord audit = get(tranId);
        String reason = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
        audit.setStatus("FAILED");
        audit.setFailedCount(1);
        audit.setDetails(toJson(List.of(Map.of("job_code", audit.getJobCode(), "error", reason))));
        complete(audit);
        if (exception instanceof TransformationException te
                && (te.getType() == TransformationException.Type.FEED_INCOMPLETE
                    || te.getType() == TransformationException.Type.VOLUME_CHANGE)) {
            errors.save(error(tranId, audit.getJobCode(), te.getType().name(), null, reason, null));
        }
    }

    /** Marks a job that was not started (for example because a dependency failed) as FAILED. */
    @Transactional
    public String skipped(JobConfig job, String reason) {
        String tranId = start(job);
        failure(tranId, new IllegalStateException("Skipped: " + reason));
        return tranId;
    }

    /** One audit row, for the run-status endpoint. */
    @Transactional(readOnly = true)
    public AuditRecord get(String tranId) {
        return audits.findById(tranId)
                .orElseThrow(() -> TransformationException.config("Run " + tranId + " does not exist"));
    }

    /** The last 20 runs of a job, newest first. */
    @Transactional(readOnly = true)
    public List<AuditRecord> history(String jobCode) {
        return audits.findTop20ByJobCodeOrderByStartedOnDesc(jobCode);
    }

    /** True when the job's most recent run succeeded. */
    @Transactional(readOnly = true)
    public boolean lastRunSucceeded(String jobCode) {
        return audits.findFirstByJobCodeOrderByStartedOnDesc(jobCode)
                .map(audit -> "SUCCESS".equals(audit.getStatus()))
                .orElse(false);
    }

    /** Error rows of one run. */
    @Transactional(readOnly = true)
    public List<ErrorRecord> errorsOf(String tranId) {
        return errors.findByTranIdOrderById(tranId);
    }

    // ---------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------

    /** Sets completed_on and total_time_taken_mins, then saves. */
    private void complete(AuditRecord audit) {
        audit.setCompletedOn(LocalDateTime.now());
        long seconds = Duration.between(audit.getStartedOn(), audit.getCompletedOn()).toSeconds();
        audit.setTotalTimeTakenMins(BigDecimal.valueOf(seconds).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP));
        audits.save(audit);
    }

    /** One MISSING_KEY row per rejected source row and one DUPLICATE_KEY row per duplicate key. */
    private void saveErrors(String tranId, String jobCode, RunResult result) {
        List<ErrorRecord> rows = new ArrayList<>();
        for (RunResult.RejectedRow rejected : result.rejectedRows().rows()) {
            rows.add(error(tranId, jobCode, "MISSING_KEY", rejected.businessKey(), "Business key is blank",
                    rejected.sourceRow()));
        }
        for (String key : result.duplicateKeys().rows()) {
            rows.add(error(tranId, jobCode, "DUPLICATE_KEY", key, "Several different source rows; first one loaded", null));
        }
        errors.saveAll(rows);
    }

    /** Builds one transformation_error row. */
    private static ErrorRecord error(String tranId, String jobCode, String type, String key, String detail, String row) {
        ErrorRecord error = new ErrorRecord();
        error.setTranId(tranId);
        error.setJobCode(jobCode);
        error.setErrorType(type);
        error.setBusinessKey(key);
        error.setErrorDetail(detail);
        error.setSourceRow(row);
        error.setCreatedOn(OffsetDateTime.now());
        return error;
    }

    /** Writes a value as a JSON string for the jsonb columns. */
    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write JSON", e);
        }
    }
}
