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

import com.ss.corp.map.trans.v2.engine.SqlStatement;
import com.ss.corp.map.trans.v2.entity.AuditRecord;
import com.ss.corp.map.trans.v2.entity.ErrorRecord;
import com.ss.corp.map.trans.v2.model.BatchStarted;
import com.ss.corp.map.trans.v2.model.JobLogic;
import com.ss.corp.map.trans.v2.model.RunResult;
import com.ss.corp.map.trans.v2.model.RunStarted;
import com.ss.corp.map.trans.v2.service.TransformationAuditServiceV2;
import com.ss.corp.map.trans.v2.service.TransformationJobServiceV2;
import com.ss.corp.map.trans.v2.service.TransformationLogicServiceV2;

import lombok.RequiredArgsConstructor;

/** REST entry point of V2. Every method only hands over to a service. */
@RestController
@RequestMapping("/api/v2/transformations")
@RequiredArgsConstructor
public class TransformationControllerV2 {

    private final TransformationJobServiceV2 jobService;
    private final TransformationAuditServiceV2 auditService;
    private final TransformationLogicServiceV2 logicService;

    /** Starts one job in the background. Returns its tran_id; follow it with GET /runs/{tranId}. */
    @PostMapping("/jobs/{jobCode}/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RunStarted runJob(@PathVariable String jobCode) {
        return jobService.startJob(jobCode);
    }

    /** Starts all enabled jobs of a type (MASTER, MAPPING or ALL) in dependency order. Returns the order. */
    @PostMapping("/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public BatchStarted runAll(@RequestParam(defaultValue = "ALL") String jobType) {
        return jobService.startBatch(jobType);
    }

    /** Runs one job and rolls it back: shows the counts a real run would produce. */
    @PostMapping("/jobs/{jobCode}/dry-run")
    public RunResult dryRun(@PathVariable String jobCode) {
        return jobService.dryRun(jobCode);
    }

    /** The SQL a job would run (preview query and load statement), with parameters. */
    @GetMapping("/jobs/{jobCode}/sql")
    public List<SqlStatement> previewSql(@PathVariable String jobCode) {
        return jobService.previewSql(jobCode);
    }

    /** The job's business logic in plain English: sources, joins, filters, column rules and the steps of a run. */
    @GetMapping("/jobs/{jobCode}/logic")
    public JobLogic logic(@PathVariable String jobCode) {
        return logicService.describe(jobCode);
    }

    /** The last 20 runs of a job. */
    @GetMapping("/jobs/{jobCode}/runs")
    public List<AuditRecord> history(@PathVariable String jobCode) {
        return auditService.history(jobCode);
    }

    /** One run's audit row (status RUNNING, SUCCESS or FAILED, with counts). */
    @GetMapping("/runs/{tranId}")
    public AuditRecord run(@PathVariable String tranId) {
        return auditService.get(tranId);
    }

    /** One run's error rows (rejected rows, duplicate keys, safety-check failures). */
    @GetMapping("/runs/{tranId}/errors")
    public List<ErrorRecord> errors(@PathVariable String tranId) {
        return auditService.errorsOf(tranId);
    }
}
