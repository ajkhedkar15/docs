package com.ss.corp.map.trans.v2.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.ss.corp.map.trans.v2.sql.SqlStatement;
import com.ss.corp.map.trans.v2.entity.AuditRecord;
import com.ss.corp.map.trans.v2.entity.ErrorRecord;
import com.ss.corp.map.trans.v2.model.BatchStarted;
import com.ss.corp.map.trans.v2.model.JobLogic;
import com.ss.corp.map.trans.v2.model.RunResult;
import com.ss.corp.map.trans.v2.model.RunStarted;
import com.ss.corp.map.trans.v2.service.TransformationAuditServiceV2;
import com.ss.corp.map.trans.v2.service.TransformationJobServiceV2;
import com.ss.corp.map.trans.v2.service.TransformationLogicServiceV2;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * REST entry point of V2. Every method only hands over to a service.
 * Which one to use: run ONE job by its code with /jobs/{jobCode}/run; run a GROUP of jobs with /run?jobType=.
 */
@Tag(name = "Transformations V2",
        description = "Run one job: POST /jobs/{jobCode}/run. Run a group: POST /run?jobType=MASTER|MAPPING|ALL. "
                + "Follow a run: GET /runs/{tranId}.")
@RestController
@RequestMapping("/api/v2/transformations")
@RequiredArgsConstructor
public class TransformationControllerV2 {

    private static final String JOB_CODE = "Job code from transformation_job_config.job_code";
    private static final String JOB_CODE_EXAMPLE = "EST_LE_MAPPING";
    private static final String TRAN_ID = "tran_id returned when the run started";

    private final TransformationJobServiceV2 jobService;
    private final TransformationAuditServiceV2 auditService;
    private final TransformationLogicServiceV2 logicService;

    /** Starts one job in the background. Returns its tran_id; follow it with GET /runs/{tranId}. */
    @Operation(summary = "Run ONE job by its code",
            description = "Use this to run a single master or mapping job, e.g. APPLICATION_MASTER_LOAD or "
                    + "EST_LE_MAPPING. Runs in the background and returns tran_id at once; follow it with "
                    + "GET /runs/{tranId}. Example: POST /api/v2/transformations/jobs/EST_LE_MAPPING/run")
    @PostMapping("/jobs/{jobCode}/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RunStarted runJob(@Parameter(description = JOB_CODE, example = JOB_CODE_EXAMPLE)
                             @PathVariable String jobCode) {
        return jobService.startJob(jobCode);
    }

    /** Starts all enabled jobs of a type (MASTER, MAPPING or ALL) in dependency order. Returns the order. */
    @Operation(summary = "Run a GROUP of jobs (MASTER, MAPPING or ALL)",
            description = "Runs every enabled job whose job_type matches, one after another in dependency order. "
                    + "jobType is NOT a job code: to run one job use POST /jobs/{jobCode}/run. "
                    + "Returns jobOrder (the jobs it will run). Example: POST /api/v2/transformations/run?jobType=MAPPING")
    @PostMapping("/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public BatchStarted runAll(@Parameter(description = "Which group of jobs to run",
                                       schema = @Schema(allowableValues = {"MASTER", "MAPPING", "ALL"},
                                               defaultValue = "ALL"))
                               @RequestParam(defaultValue = "ALL") String jobType) {
        return jobService.startBatch(jobType);
    }

    /** Runs one job and rolls it back: shows the counts a real run would produce. */
    @Operation(summary = "Test ONE job without saving (dry run)",
            description = "Runs the job and rolls everything back. Use it after a config change to see the "
                    + "inserted / updated / deactivated counts before a real run. Waits for the result. "
                    + "Example: POST /api/v2/transformations/jobs/EST_LE_MAPPING/dry-run")
    @PostMapping("/jobs/{jobCode}/dry-run")
    public RunResult dryRun(@Parameter(description = JOB_CODE, example = JOB_CODE_EXAMPLE)
                            @PathVariable String jobCode) {
        return jobService.dryRun(jobCode);
    }

    /** The SQL a job would run (preview query and load statement), with parameters. */
    @Operation(summary = "Show the SQL of ONE job",
            description = "Returns the SQL the job builds from its config (preview query and load), with "
                    + "parameters. Use it to debug a mapping in DBeaver. Runs nothing. "
                    + "Example: GET /api/v2/transformations/jobs/EST_LE_MAPPING/sql")
    @GetMapping("/jobs/{jobCode}/sql")
    public List<SqlStatement> previewSql(@Parameter(description = JOB_CODE, example = JOB_CODE_EXAMPLE)
                                         @PathVariable String jobCode) {
        return jobService.previewSql(jobCode);
    }

    /** The job's business logic in plain English: sources, joins, filters, column rules and the steps of a run. */
    @Operation(summary = "Explain ONE job in plain English",
            description = "Sources, joins, filters, column rules and run steps, read from the config. Runs nothing. "
                    + "Example: GET /api/v2/transformations/jobs/EST_LE_MAPPING/logic")
    @GetMapping("/jobs/{jobCode}/logic")
    public JobLogic logic(@Parameter(description = JOB_CODE, example = JOB_CODE_EXAMPLE)
                          @PathVariable String jobCode) {
        return logicService.describe(jobCode);
    }

    /** The last 20 runs of a job. */
    @Operation(summary = "Last 20 runs of ONE job",
            description = "Audit rows of the job's recent runs, newest first. "
                    + "Example: GET /api/v2/transformations/jobs/EST_LE_MAPPING/runs")
    @GetMapping("/jobs/{jobCode}/runs")
    public List<AuditRecord> history(@Parameter(description = JOB_CODE, example = JOB_CODE_EXAMPLE)
                                     @PathVariable String jobCode) {
        return auditService.history(jobCode);
    }

    /** One run's audit row (status RUNNING, SUCCESS or FAILED, with counts). */
    @Operation(summary = "Status of ONE run",
            description = "RUNNING, SUCCESS or FAILED, with counts. Call it with the tran_id from a run. "
                    + "This is GET only: it does not start anything.")
    @GetMapping("/runs/{tranId}")
    public AuditRecord run(@Parameter(description = TRAN_ID) @PathVariable String tranId) {
        return auditService.get(tranId);
    }

    /** One run's error rows (rejected rows, duplicate keys, safety-check failures). */
    @Operation(summary = "Errors of ONE run",
            description = "Rejected rows, duplicate keys and safety-check failures of a run. Use it when "
                    + "GET /runs/{tranId} says FAILED or shows rejected rows.")
    @GetMapping("/runs/{tranId}/errors")
    public List<ErrorRecord> errors(@Parameter(description = TRAN_ID) @PathVariable String tranId) {
        return auditService.errorsOf(tranId);
    }
}
