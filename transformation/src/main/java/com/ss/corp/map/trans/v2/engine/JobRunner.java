package com.ss.corp.map.trans.v2.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.exception.TransformationException.Type;
import com.ss.corp.map.trans.v2.handler.HandlerResult;
import com.ss.corp.map.trans.v2.handler.JobHandler;
import com.ss.corp.map.trans.v2.handler.JobHandlerRegistry;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.RunResult;
import com.ss.corp.map.trans.v2.model.RunResult.RejectedRow;
import com.ss.corp.map.trans.v2.model.RunResult.Sample;
import com.ss.corp.map.trans.v2.sql.JobSql;
import com.ss.corp.map.trans.v2.sql.SqlStatement;

import lombok.extern.slf4j.Slf4j;

/**
 * Runs one job inside one database transaction. Any exception rolls everything back, so the target
 * is either fully loaded or left exactly as it was. A dry run does all the work and then rolls back.
 */
@Slf4j
@Component
public class JobRunner {


    private final JobSql jobSql;
    private final JobHandlerRegistry handlers;
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate newTransaction;

    public JobRunner(JobSql jobSql, JobHandlerRegistry handlers, NamedParameterJdbcTemplate jdbc,
            PlatformTransactionManager transactionManager) {
        this.jobSql = jobSql;
        this.handlers = handlers;
        this.jdbc = jdbc;
        // Always a NEW transaction: a failure here can never mark a caller's transaction rollback-only.
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Runs the job. With dryRun=true nothing is kept. */
    public RunResult run(JobDefinition definition, String tranId, boolean dryRun) {
        // Run every step in one new transaction, so a failure anywhere rolls back the whole run
        return newTransaction.execute(status -> {
            RunResult result = runSteps(definition, tranId, dryRun);
            // Dry run: keep the counts but throw away every change
            if (dryRun) {
                status.setRollbackOnly();
            }
            return result;
        });
    }

    /**
     * The steps of a run, in order. Each step is one small method below.
     * KEEP IN SYNC with TransformationLogicServiceV2.steps: it explains these steps in plain English
     * (GET /jobs/{jobCode}/logic), so add, remove or move a step there too.
     */
    private RunResult runSteps(JobDefinition definition, String tranId, boolean dryRun) {
        JobConfig job = definition.job();
        // 1. Lock the job, so a second run of the same job fails fast instead of running twice
        lockJob(job);
        logStep(job, "1. locked; load_mode={}, target={}.{}", job.getLoadMode(), job.getTargetSchema(), job.getTargetTable());
        // HANDLER jobs: the engine only checks the source (steps 3, 4, 5) and the handler writes the target (10)
        if ("HANDLER".equals(job.getLoadMode())) {
            return runHandlerJob(definition, tranId, dryRun);
        }
        // 2. Count the active target rows now; the safety checks in step 8 compare against it
        int existing = countActiveRows(job);
        logStep(job, "2. target has {} active rows before the run", existing);
        // 3. Make sure the driver source has data (an empty driver stops the run)
        Map<String, String> snapshots = checkSources(definition);
        // 4. Find keys with more than one different source row (reported, the first row is loaded)
        Sample<String> duplicates = findDuplicateKeys(definition);
        // 5. Find source rows with a blank business key (reported and skipped)
        Sample<RejectedRow> rejected = findRejectedRows(definition);
        // 6. FULL_RELOAD only: delete the target rows before loading them again
        boolean fullReload = "FULL_RELOAD".equals(job.getLoadMode());
        if (fullReload) {
            int cleared = execute("clear target", jobSql.clearTarget(job));
            logStep(job, "6. FULL_RELOAD: deleted {} target rows", cleared);
        }
        // 7. The load: one INSERT ... SELECT ... ON CONFLICT that also returns its counts
        Map<String, Object> counts = load(definition, tranId);
        logStep(job, "7. load: inserted={}, updated={}, unchanged={}, reactivated={}", count(counts, "inserted_count"),
                count(counts, "updated_count"), count(counts, "unchanged_count"), count(counts, "reactivated_count"));
        // 8. Safety checks: too few rows or too big a drop throws, which rolls the load back
        int loaded = count(counts, "inserted_count") + count(counts, "updated_count") + count(counts, "unchanged_count");
        checkRowCounts(job, existing, loaded);
        logStep(job, "8. safety checks passed: {} rows loaded, {} active before", loaded, existing);
        // 9. SYNC only: rows this run did not write get is_active = false
        int deactivated = "SYNC".equals(job.getLoadMode())
                ? execute("deactivate missing rows", jobSql.deactivateMissingRows(job, tranId)) : 0;
        logStep(job, "9. deactivated {} rows not in this run ({})", deactivated, job.getLoadMode());

        // Collect the counts of all steps for the audit row and the REST answer
        RunResult result = new RunResult(existing, count(counts, "inserted_count"), count(counts, "updated_count"),
                count(counts, "unchanged_count"), count(counts, "reactivated_count"), deactivated,
                fullReload ? existing : 0, snapshots, duplicates, rejected, new ArrayList<>(),
                new ArrayList<>(), dryRun);
        // 10. The job's Java handler, if it has one (same transaction)
        runHandler(definition, tranId, result);
        return result;
    }

    /**
     * load_mode HANDLER: the engine reads and checks the source (steps 3-5) and the handler writes the target
     * (step 10). Steps 2 and 6-9 are skipped because the handler owns the target table.
     */
    private RunResult runHandlerJob(JobDefinition definition, String tranId, boolean dryRun) {
        // 3, 4, 5. The same source checks as a normal run
        Map<String, String> snapshots = checkSources(definition);
        Sample<String> duplicates = findDuplicateKeys(definition);
        Sample<RejectedRow> rejected = findRejectedRows(definition);
        // Find the handler for handler_key; a HANDLER job without one is a config error
        String key = definition.job().getHandlerKey();
        JobHandler handler = handlers.find(key).orElseThrow(() -> TransformationException.config(
                "Job " + definition.jobCode() + " has load_mode HANDLER but no V2 handler for handler_key " + key));
        // 10. The handler writes the target and returns its counts and the rows to report
        logStep(definition.job(), "10. handler {} starts", key);
        HandlerResult outcome = handler.afterLoad(definition, tranId);
        logStep(definition.job(), "10. handler {}: {}", key, outcome.summary());
        // Turn the handler's counts into the run result (warnings and error rows included)
        RunResult result = new RunResult(0, outcome.inserted(), outcome.updated(), outcome.unchanged(), 0,
                outcome.deactivated(), 0, snapshots, duplicates, rejected, new ArrayList<>(), new ArrayList<>(), dryRun);
        result.warnings().add("handler " + key + ": " + outcome.summary());
        result.handlerErrors().addAll(outcome.errors());
        return result;
    }

    /** 1. Transaction-level advisory lock, released at commit/rollback. A second run of the same job fails fast. */
    private void lockJob(JobConfig job) {
        Boolean locked = jdbc.queryForObject(JobSql.LOCK_SQL,
                new MapSqlParameterSource("lockKey", "map-trans-job:" + job.getJobCode()), Boolean.class);
        if (!Boolean.TRUE.equals(locked)) {
            throw new TransformationException(Type.ALREADY_RUNNING, "Job " + job.getJobCode() + " is already running");
        }
    }

    /** 2. Active rows in the target before the run. */
    private int countActiveRows(JobConfig job) {
        SqlStatement statement = jobSql.activeRowCount(job);
        logSql("active row count", statement);
        Integer count = jdbc.queryForObject(statement.sql(), statement.params(), Integer.class);
        return count == null ? 0 : count;
    }

    /**
     * 3. For each COMPLETE_SNAPSHOT source, finds its latest snapshot date.
     * An empty DRIVER fails the run; an empty JOINED source is only logged.
     */
    private Map<String, String> checkSources(JobDefinition definition) {
        Map<String, String> snapshots = new LinkedHashMap<>();
        for (SourceConfig source : definition.sourcesInJoinOrder()) {
            String alias = JobDefinition.alias(source.getAlias());
            if (!"COMPLETE_SNAPSHOT".equals(source.getLatestMode())) {
                snapshots.put(alias, source.getLatestMode());
                continue;
            }
            SqlStatement statement = jobSql.latestSnapshot(source);
            logSql("latest snapshot of " + alias, statement);
            String latest = jdbc.queryForObject(statement.sql(), statement.params(), String.class);
            if (latest == null && "DRIVER".equals(source.getRole())) {
                throw new TransformationException(Type.FEED_INCOMPLETE, "Driver source " + alias + " is empty");
            }
            if (latest == null) {
                log.warn("Job {}: joined source {} is empty", definition.jobCode(), alias);
            }
            snapshots.put(alias, latest);
        }
        logStep(definition.job(), "3. sources checked (latest snapshot or mode per alias): {}", snapshots);
        return snapshots;
    }

    /** 4. Keys that have more than one different source row. Not fatal: the first row is loaded. */
    private Sample<String> findDuplicateKeys(JobDefinition definition) {
        SqlStatement statement = jobSql.duplicateKeys(definition);
        logSql("duplicate keys", statement);
        List<Map<String, Object>> rows = jdbc.queryForList(statement.sql(), statement.params());
        if (rows.isEmpty()) {
            logStep(definition.job(), "4. no duplicate keys");
            return Sample.none();
        }
        List<String> keys = rows.stream().map(row -> String.valueOf(row.get("dup_key"))).toList();
        log.warn("Job {}: {} duplicate key(s), e.g. {}", definition.jobCode(), count(rows.getFirst(), "total"), keys);
        return new Sample<>(count(rows.getFirst(), "total"), keys);
    }

    /** 5. Source rows skipped because their business key is blank. Not fatal: they are reported. */
    private Sample<RejectedRow> findRejectedRows(JobDefinition definition) {
        SqlStatement statement = jobSql.rejectedRows(definition);
        logSql("rejected rows", statement);
        List<Map<String, Object>> rows = jdbc.queryForList(statement.sql(), statement.params());
        if (rows.isEmpty()) {
            logStep(definition.job(), "5. no rows rejected (blank key)");
            return Sample.none();
        }
        List<RejectedRow> rejected = rows.stream()
                .map(row -> new RejectedRow((String) row.get("business_key"), (String) row.get("source_row")))
                .toList();
        log.warn("Job {}: {} row(s) rejected (blank key)", definition.jobCode(), count(rows.getFirst(), "total"));
        return new Sample<>(count(rows.getFirst(), "total"), rejected);
    }

    /** 7. Runs the load statement. It returns one row with inserted/updated/unchanged/reactivated counts. */
    private Map<String, Object> load(JobDefinition definition, String tranId) {
        SqlStatement statement = jobSql.load(definition);
        MapSqlParameterSource params = new MapSqlParameterSource(statement.params())
                .addValue(JobSql.TRAN_ID_PARAM, tranId);
        logSql("load", statement);
        return jdbc.queryForMap(statement.sql(), params);
    }

    /**
     * 8. Safety checks after the load. Throwing rolls back the load (and the FULL_RELOAD delete),
     * so an empty or broken feed can never wipe good data.
     */
    public static void checkRowCounts(JobConfig job, int existing, int loaded) {
        boolean removesMissingRows = !"UPSERT".equals(job.getLoadMode());
        if (removesMissingRows && loaded == 0 && existing > 0) {
            throw new TransformationException(Type.FEED_INCOMPLETE, "Job " + job.getJobCode() + " produced 0 rows but the"
                    + " target has " + existing + " active rows; previous data kept");
        }
        int minRows = job.getMinRowCount() == null ? 0 : job.getMinRowCount();
        if (loaded < minRows) {
            throw new TransformationException(Type.FEED_INCOMPLETE, "Job " + job.getJobCode() + " produced " + loaded
                    + " rows, below min_row_count " + minRows + "; previous data kept");
        }
        BigDecimal maxDrop = job.getMaxDropPercent();
        if (maxDrop == null || existing == 0 || loaded >= existing) {
            return;
        }
        BigDecimal drop = BigDecimal.valueOf((existing - loaded) * 100L)
                .divide(BigDecimal.valueOf(existing), 2, RoundingMode.HALF_UP);
        if (drop.compareTo(maxDrop) > 0) {
            throw new TransformationException(Type.VOLUME_CHANGE, "Job " + job.getJobCode() + " would drop from "
                    + existing + " to " + loaded + " rows (" + drop + "%), above max_drop_percent " + maxDrop);
        }
    }

    /** 10. Calls the job's handler, if it has one. A handler_key without a V2 handler is reported, not fatal. */
    private void runHandler(JobDefinition definition, String tranId, RunResult result) {
        // No handler_key: nothing to do
        String key = definition.job().getHandlerKey();
        if (key == null || key.isBlank()) {
            return;
        }
        // A handler_key without a V2 handler is only a warning: the SQL load is already done
        JobHandler handler = handlers.find(key).orElse(null);
        if (handler == null) {
            result.warnings().add("handler_key " + key + " has no V2 handler yet; only the SQL load was done");
            return;
        }
        // Run the handler and add its summary and error rows to the run result
        logStep(definition.job(), "10. handler {} starts", key);
        HandlerResult outcome = handler.afterLoad(definition, tranId);
        logStep(definition.job(), "10. handler {}: {}", key, outcome.summary());
        result.warnings().add("handler " + key + ": " + outcome.summary());
        result.handlerErrors().addAll(outcome.errors());
    }

    // ---------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------

    /** Runs an UPDATE/DELETE and returns the number of rows changed. */
    private int execute(String step, SqlStatement statement) {
        logSql(step, statement);
        return jdbc.update(statement.sql(), statement.params());
    }

    /** One INFO line per step, e.g. "Job EST_LE_MAPPING | 7. load: inserted=3, ...". SQL is at DEBUG (logSql). */
    private static void logStep(JobConfig job, String message, Object... args) {
        if (log.isInfoEnabled()) {
            log.info("Job " + job.getJobCode() + " | " + message, args);
        }
    }

    /** Logs a statement at DEBUG with its parameters, ready to paste into DBeaver. */
    private static void logSql(String step, SqlStatement statement) {
        if (log.isDebugEnabled()) {
            log.debug("{} SQL:\n{}\nparameters: {}", step, statement.sql(), statement.params());
        }
    }

    /** Reads a count column as int (null = 0). */
    private static int count(Map<String, Object> row, String column) {
        return row.get(column) instanceof Number number ? number.intValue() : 0;
    }
}
