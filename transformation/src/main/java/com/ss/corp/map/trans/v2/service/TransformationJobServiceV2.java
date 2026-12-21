package com.ss.corp.map.trans.v2.service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import com.ss.corp.map.trans.v2.engine.JobRunner;
import com.ss.corp.map.trans.v2.sql.JobSql;
import com.ss.corp.map.trans.v2.sql.SqlStatement;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.model.BatchStarted;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.RunResult;
import com.ss.corp.map.trans.v2.model.RunStarted;

import lombok.extern.slf4j.Slf4j;

/**
 * What the controller calls. For each job: read the config, open an audit row, run the SQL, close the audit row.
 * Real runs happen in the background; dry runs and SQL previews answer straight away.
 */
@Slf4j
@Service
public class TransformationJobServiceV2 {

    private final TransformationConfigServiceV2 config;
    private final TransformationAuditServiceV2 audit;
    private final JobRunner runner;
    private final JobSql jobSql;
    private final ExecutorService executor;
    /** The values /run?jobType= accepts. */
    private static final Set<String> JOB_TYPES = Set.of("MASTER", "MAPPING", "ALL");

    public TransformationJobServiceV2(TransformationConfigServiceV2 config, TransformationAuditServiceV2 audit,
            JobRunner runner, JobSql jobSql, @Qualifier("transformationV2Executor") ExecutorService executor) {
        this.config = config;
        this.audit = audit;
        this.runner = runner;
        this.jobSql = jobSql;
        this.executor = executor;
    }

    /** Starts one job in the background and returns its tran_id at once. */
    public RunStarted startJob(String jobCode) {
        // Read the job's config row; fails if the job is unknown or excluded from V2
        JobConfig job = runnableJob(jobCode);
        // Open the audit row (status RUNNING) so the caller gets a tran_id to follow
        String tranId = audit.start(job);
        // Run the job in the background; the audit row is closed when it ends
        executor.submit(() -> runAndAudit(job, tranId));
        return new RunStarted(jobCode, tranId, "RUNNING");
    }

    /**
     * Starts every enabled job of a type (MASTER, MAPPING or ALL) in the background, in dependency order.
     * A job whose dependency failed in this batch is skipped (and audited as FAILED).
     */
    public BatchStarted startBatch(String jobType) {
        // Only a job type is allowed here; a job code goes to POST /jobs/{jobCode}/run
        if (!JOB_TYPES.contains(jobType.trim().toUpperCase())) {
            throw TransformationException.config("jobType must be MASTER, MAPPING or ALL, not " + jobType
                    + ". To run one job use POST /api/v2/transformations/jobs/" + jobType.trim() + "/run");
        }
        // Every enabled job of the type, sorted so each job comes after the jobs it depends on
        List<JobConfig> ordered = config.sortByDependencies(config.findRunnableJobs(jobType.trim()));
        // Run them one by one in the background
        executor.submit(() -> runBatch(ordered));
        return new BatchStarted(jobType.toUpperCase(), ordered.stream().map(JobConfig::getJobCode).toList());
    }

    /** Runs one job now and rolls everything back. Shows what a real run would do. No audit row. */
    public RunResult dryRun(String jobCode) {
        // Read all config rows of the job (sources, joins, filters, columns)
        JobDefinition definition = config.loadDefinition(runnableJob(jobCode).getJobCode());
        // Run every step, then roll back (dryRun = true)
        return runner.run(definition, "dry-run", true);
    }

    /** The SQL a job would run: the load statement and the rows preview. Touches no data. */
    public List<SqlStatement> previewSql(String jobCode) {
        // Read all config rows of the job
        JobDefinition definition = config.loadDefinition(jobCode);
        // Build (not run) the preview query and the load statement
        return List.of(jobSql.preview(definition), jobSql.load(definition));
    }

    // ---------------------------------------------------------------------------------
    // Background work
    // ---------------------------------------------------------------------------------

    /** Runs the jobs one after another. Skips a job when one of its dependencies did not succeed. */
    private void runBatch(List<JobConfig> ordered) {
        Set<String> failed = new HashSet<>();
        for (JobConfig job : ordered) {
            // Skip the job (audited as FAILED) when a job it depends on did not succeed
            String blockedBy = failedDependency(job, ordered, failed);
            if (blockedBy != null) {
                audit.skipped(job, "dependency " + blockedBy + " did not succeed");
                failed.add(job.getJobCode());
                continue;
            }
            // Run it; remember a failure so the jobs that depend on it are skipped
            if (!runAndAudit(job, audit.start(job))) {
                failed.add(job.getJobCode());
            }
        }
    }

    /**
     * The first dependency of this job that did not succeed, or null if all are fine.
     * A dependency in this batch must not have failed; one outside the batch must have a successful last run.
     */
    private String failedDependency(JobConfig job, List<JobConfig> batch, Set<String> failed) {
        Set<String> inBatch = new HashSet<>(batch.stream().map(JobConfig::getJobCode).toList());
        for (String dependency : config.dependenciesOf(job.getJobCode())) {
            boolean ok = inBatch.contains(dependency) ? !failed.contains(dependency) : audit.lastRunSucceeded(dependency);
            if (!ok) {
                return dependency;
            }
        }
        return null;
    }

    /** Loads the config, runs the job and records SUCCESS or FAILED. Never throws. */
    private boolean runAndAudit(JobConfig job, String tranId) {
        try {
            log.info("Job {} started, tran_id={}", job.getJobCode(), tranId);
            // Read the job's config and run all its steps (one transaction)
            RunResult result = runner.run(config.loadDefinition(job.getJobCode()), tranId, false);
            // Close the audit row as SUCCESS with the counts, and save the error rows
            audit.success(tranId, result);
            log.info("Job {} done: inserted={}, updated={}, unchanged={}, deactivated={}, deleted={}", job.getJobCode(),
                    result.inserted(), result.updated(), result.unchanged(), result.deactivated(), result.deleted());
            return true;
        } catch (Exception e) {
            log.error("Job {} failed, tran_id={}", job.getJobCode(), tranId, e);
            // Close the audit row as FAILED with the error message (the run was rolled back)
            audit.failure(tranId, e);
            return false;
        }
    }

    /** The job's config, if V2 is allowed to run it. */
    private JobConfig runnableJob(String jobCode) {
        JobConfig job = config.getJob(jobCode);
        if (config.isExcluded(jobCode)) {
            throw TransformationException.config("Job " + jobCode + " is not run by V2 yet (transformation.v2.excluded-jobs)");
        }
        return job;
    }
}
