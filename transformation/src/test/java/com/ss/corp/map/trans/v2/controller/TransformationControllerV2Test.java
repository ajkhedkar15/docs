package com.ss.corp.map.trans.v2.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.entity.AuditRecord;
import com.ss.corp.map.trans.v2.entity.ErrorRecord;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.exception.TransformationException.Type;
import com.ss.corp.map.trans.v2.handler.JobHandlerRegistry;
import com.ss.corp.map.trans.v2.model.BatchStarted;
import com.ss.corp.map.trans.v2.model.JobLogic;
import com.ss.corp.map.trans.v2.model.RunResult;
import com.ss.corp.map.trans.v2.model.RunResult.Sample;
import com.ss.corp.map.trans.v2.model.RunStarted;
import com.ss.corp.map.trans.v2.service.TransformationAuditServiceV2;
import com.ss.corp.map.trans.v2.service.TransformationJobServiceV2;
import com.ss.corp.map.trans.v2.service.TransformationLogicServiceV2;
import com.ss.corp.map.trans.v2.sql.SqlStatement;

/** Every endpoint and every error status, with the services mocked (no Spring context, no database). */
class TransformationControllerV2Test {

    private static final String BASE = "/api/v2/transformations";

    private final TransformationJobServiceV2 jobs = mock(TransformationJobServiceV2.class);
    private final TransformationAuditServiceV2 audit = mock(TransformationAuditServiceV2.class);
    private final TransformationLogicServiceV2 logic = mock(TransformationLogicServiceV2.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new TransformationControllerV2(jobs, audit, logic))
                .setControllerAdvice(new TransformationExceptionHandlerV2())
                .build();
    }

    @Test
    void runStartsOneJobAndAnswers202WithTheRunId() throws Exception {
        when(jobs.startJob("EST_LE_MAPPING")).thenReturn(new RunStarted("EST_LE_MAPPING", "run-1", "RUNNING"));
        mvc.perform(post(BASE + "/jobs/EST_LE_MAPPING/run"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.tranId").value("run-1"))
                .andExpect(jsonPath("$.status").value("RUNNING"));
    }

    @Test
    void runAllDefaultsToAllJobTypes() throws Exception {
        when(jobs.startBatch("ALL")).thenReturn(new BatchStarted("ALL", List.of("EST_MASTER_LOAD", "EST_LE_MAPPING")));
        mvc.perform(post(BASE + "/run"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobOrder[1]").value("EST_LE_MAPPING"));
    }

    @Test
    void runAllTakesAJobType() throws Exception {
        when(jobs.startBatch("MAPPING")).thenReturn(new BatchStarted("MAPPING", List.of()));
        mvc.perform(post(BASE + "/run").param("jobType", "MAPPING"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobType").value("MAPPING"));
    }

    @Test
    void dryRunReturnsTheCounts() throws Exception {
        when(jobs.dryRun("EST_LE_MAPPING")).thenReturn(new RunResult(5, 1, 2, 3, 0, 1, 0, Map.of(), Sample.none(),
                Sample.none(), new ArrayList<>(), new ArrayList<>(), true));
        mvc.perform(post(BASE + "/jobs/EST_LE_MAPPING/dry-run"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inserted").value(1))
                .andExpect(jsonPath("$.dryRun").value(true));
    }

    @Test
    void sqlReturnsTheStatements() throws Exception {
        when(jobs.previewSql("EST_LE_MAPPING")).thenReturn(List.of(new SqlStatement("SELECT 1", Map.of())));
        mvc.perform(get(BASE + "/jobs/EST_LE_MAPPING/sql"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].sql").value("SELECT 1"));
    }

    @Test
    void logicExplainsTheJob() throws Exception {
        JobLogic described = new TransformationLogicServiceV2(null, new JobHandlerRegistry(List.of()))
                .describe(TestJobs.estModelMapping(), List.of());
        when(logic.describe("EST_MODEL_MAPPING")).thenReturn(described);
        mvc.perform(get(BASE + "/jobs/EST_MODEL_MAPPING/logic"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobCode").value("EST_MODEL_MAPPING"))
                .andExpect(jsonPath("$.target").value("aur_map_test.est_model_mapping"));
    }

    @Test
    void runsHistoryAndErrors() throws Exception {
        AuditRecord run = new AuditRecord();
        run.setTranId("run-1");
        run.setStatus("SUCCESS");
        ErrorRecord error = new ErrorRecord();
        error.setErrorType("UNMATCHED");
        when(audit.history("EST_LE_MAPPING")).thenReturn(List.of(run));
        when(audit.get("run-1")).thenReturn(run);
        when(audit.errorsOf("run-1")).thenReturn(List.of(error));
        mvc.perform(get(BASE + "/jobs/EST_LE_MAPPING/runs")).andExpect(jsonPath("$[0].tranId").value("run-1"));
        mvc.perform(get(BASE + "/runs/run-1")).andExpect(jsonPath("$.status").value("SUCCESS"));
        mvc.perform(get(BASE + "/runs/run-1/errors")).andExpect(jsonPath("$[0].errorType").value("UNMATCHED"));
    }

    @Test
    void configErrorIs400() throws Exception {
        when(jobs.startJob("NOPE")).thenThrow(TransformationException.config("Job NOPE does not exist"));
        mvc.perform(post(BASE + "/jobs/NOPE/run"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("CONFIG"))
                .andExpect(jsonPath("$.error").value("Job NOPE does not exist"));
    }

    @Test
    void alreadyRunningIs409() throws Exception {
        when(jobs.dryRun("EST_LE_MAPPING")).thenThrow(new TransformationException(Type.ALREADY_RUNNING, "running"));
        mvc.perform(post(BASE + "/jobs/EST_LE_MAPPING/dry-run")).andExpect(status().isConflict());
    }

    @Test
    void safetyCheckFailuresAre422() throws Exception {
        when(jobs.dryRun("A")).thenThrow(new TransformationException(Type.FEED_INCOMPLETE, "empty"));
        when(jobs.dryRun("B")).thenThrow(new TransformationException(Type.VOLUME_CHANGE, "drop"));
        mvc.perform(post(BASE + "/jobs/A/dry-run")).andExpect(status().isUnprocessableEntity());
        mvc.perform(post(BASE + "/jobs/B/dry-run")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type").value("VOLUME_CHANGE"));
    }
}
