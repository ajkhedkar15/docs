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
import lombok.extern.slf4j.Slf4j;

/**
 * Writes transformation_audit (one row per run) and transformation_error (rejected rows, duplicate keys, failures).
 * Each method commits on its own, so the audit survives even when the run itself is rolled back.
 * Error rows are saved after the audit row, separately: if saving them fails, the run's status is kept.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransformationAuditServiceV2 {

    private final AuditRecordRepository audits;
    private final ErrorRecordRepository errors;
    private final ObjectMapper json;

    /** Creates the RUNNING audit row for a new run and returns its tran_id. */
    @Transactional
    public String start(JobConfig job) {
        // A new audit row with a new tran_id, status RUNNING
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

    /** Marks the run SUCCESS with its counts, then records rejected rows and duplicate keys as error rows. */
    public void success(String tranId, RunResult result) {
        // Fill the audit row with the run's counts and warnings, and close it as SUCCESS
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
        audit.setDetails(warningsJson(result.warnings()));
        complete(audit);
        // Save rejected rows, duplicate keys and handler problems as error rows (own transaction);
        // if that fails the run stays SUCCESS and gets a warning
        List<ErrorRecord> rows = errorRows(tranId, audit.getJobCode(), result);
        if (!saveErrorRows(audit, rows)) {
            result.warnings().add(rows.size() + " error row(s) could not be saved; see the application log");
            audit.setDetails(warningsJson(result.warnings()));
            audits.save(audit);
        }
    }

    /** Marks the run FAILED with the reason. Safety-check failures also get an error row. */
    public void failure(String tranId, Exception exception) {
        // Close the audit row as FAILED with the error message
        AuditRecord audit = get(tranId);
        String reason = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
        audit.setStatus("FAILED");
        audit.setFailedCount(1);
        audit.setDetails(toJson(List.of(Map.of("job_code", audit.getJobCode(), "error", reason))));
        complete(audit);
        // A safety-check failure (empty feed, too big a drop) also gets an error row
        if (exception instanceof TransformationException te
                && (te.getType() == TransformationException.Type.FEED_INCOMPLETE
                    || te.getType() == TransformationException.Type.VOLUME_CHANGE)) {
            saveErrorRows(audit, List.of(error(tranId, audit.getJobCode(), te.getType().name(), null, reason, null)));
        }
    }

    /** Marks a job that was not started (for example because a dependency failed) as FAILED. */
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

    /**
     * Saves error rows in their own transaction (all or none). Returns false instead of throwing when that fails,
     * so a problem with transformation_error can never turn a good load into FAILED.
     */
    private boolean saveErrorRows(AuditRecord audit, List<ErrorRecord> rows) {
        if (rows.isEmpty()) {
            return true;
        }
        try {
            errors.saveAll(rows);
            return true;
        } catch (RuntimeException e) {
            log.warn("Job {}: could not save {} error row(s) for tran_id={}", audit.getJobCode(), rows.size(),
                    audit.getTranId(), e);
            return false;
        }
    }

    /** One MISSING_KEY row per rejected row, one DUPLICATE_KEY row per duplicate key, plus the handler's rows. */
    private static List<ErrorRecord> errorRows(String tranId, String jobCode, RunResult result) {
        List<ErrorRecord> rows = new ArrayList<>();
        for (RunResult.RejectedRow rejected : result.rejectedRows().rows()) {
            rows.add(error(tranId, jobCode, "MISSING_KEY", rejected.businessKey(), "Business key is blank",
                    rejected.sourceRow()));
        }
        for (String key : result.duplicateKeys().rows()) {
            rows.add(error(tranId, jobCode, "DUPLICATE_KEY", key, "Several different source rows; first one loaded", null));
        }
        for (RunResult.HandlerError handlerError : result.handlerErrors()) {
            rows.add(error(tranId, jobCode, handlerError.errorType(), handlerError.businessKey(), handlerError.detail(),
                    null));
        }
        return rows;
    }

    /** The run's warnings as the details JSON: [{"warning": "..."}, ...]. */
    private String warningsJson(List<String> warnings) {
        return toJson(warnings.stream().map(warning -> Map.of("warning", warning)).toList());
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
