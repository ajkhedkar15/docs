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

import lombok.extern.slf4j.Slf4j;

/**
 * Runs one job inside one database transaction. Any exception rolls everything back, so the target
 * is either fully loaded or left exactly as it was. A dry run does all the work and then rolls back.
 */
@Slf4j
@Component
public class JobRunner {

    private static final String LOCK_SQL = "SELECT pg_try_advisory_xact_lock(hashtext(:lockKey))";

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
        return newTransaction.execute(status -> {
            RunResult result = runSteps(definition, tranId, dryRun);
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
        lockJob(job);                                                        // 1. one run per job at a time
        logStep(job, "1. locked; load_mode={}, target={}.{}", job.getLoadMode(), job.getTargetSchema(), job.getTargetTable());
        if ("HANDLER".equals(job.getLoadMode())) {
            return runHandlerJob(definition, tranId, dryRun);                // steps 3, 4, 5, 10 only
        }
        int existing = countActiveRows(job);                                 // 2. baseline for the safety checks
        logStep(job, "2. target has {} active rows before the run", existing);
        Map<String, String> snapshots = checkSources(definition);            // 3. the driver must have data
        Sample<String> duplicates = findDuplicateKeys(definition);           // 4. report only
        Sample<RejectedRow> rejected = findRejectedRows(definition);         // 5. report only
        boolean fullReload = "FULL_RELOAD".equals(job.getLoadMode());
        if (fullReload) {
            int cleared = execute("clear target", jobSql.clearTarget(job)); // 6. FULL_RELOAD only
            logStep(job, "6. FULL_RELOAD: deleted {} target rows", cleared);
        }
        Map<String, Object> counts = load(definition, tranId);               // 7. the load itself
        logStep(job, "7. load: inserted={}, updated={}, unchanged={}, reactivated={}", count(counts, "inserted_count"),
                count(counts, "updated_count"), count(counts, "unchanged_count"), count(counts, "reactivated_count"));
        int loaded = count(counts, "inserted_count") + count(counts, "updated_count") + count(counts, "unchanged_count");
        checkRowCounts(job, existing, loaded);                               // 8. may throw = roll back
        logStep(job, "8. safety checks passed: {} rows loaded, {} active before", loaded, existing);
        int deactivated = "SYNC".equals(job.getLoadMode())                   // 9. SYNC only
                ? execute("deactivate missing rows", jobSql.deactivateMissingRows(job, tranId)) : 0;
        logStep(job, "9. deactivated {} rows not in this run ({})", deactivated, job.getLoadMode());

        RunResult result = new RunResult(existing, count(counts, "inserted_count"), count(counts, "updated_count"),
                count(counts, "unchanged_count"), count(counts, "reactivated_count"), deactivated,
                fullReload ? existing : 0, snapshots, duplicates, rejected, new ArrayList<>(),
                new ArrayList<>(), dryRun);
        runHandler(definition, tranId, result);                              // 10. optional extra step
        return result;
    }

    /**
     * load_mode HANDLER: the engine reads and checks the source (steps 3-5) and the handler writes the target
     * (step 10). Steps 2 and 6-9 are skipped because the handler owns the target table.
     */
    private RunResult runHandlerJob(JobDefinition definition, String tranId, boolean dryRun) {
        Map<String, String> snapshots = checkSources(definition);           // 3.
        Sample<String> duplicates = findDuplicateKeys(definition);          // 4.
        Sample<RejectedRow> rejected = findRejectedRows(definition);        // 5.
        String key = definition.job().getHandlerKey();
        JobHandler handler = handlers.find(key).orElseThrow(() -> TransformationException.config(
                "Job " + definition.jobCode() + " has load_mode HANDLER but no V2 handler for handler_key " + key));
        logStep(definition.job(), "10. handler {} starts", key);
        HandlerResult outcome = handler.afterLoad(definition, tranId);      // 10.
        logStep(definition.job(), "10. handler {}: {}", key, outcome.summary());
        RunResult result = new RunResult(0, outcome.inserted(), outcome.updated(), outcome.unchanged(), 0,
                outcome.deactivated(), 0, snapshots, duplicates, rejected, new ArrayList<>(), new ArrayList<>(), dryRun);
        result.warnings().add("handler " + key + ": " + outcome.summary());
        result.handlerErrors().addAll(outcome.errors());
        return result;
    }

    /** 1. Transaction-level advisory lock, released at commit/rollback. A second run of the same job fails fast. */
    private void lockJob(JobConfig job) {
        Boolean locked = jdbc.queryForObject(LOCK_SQL,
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
    static void checkRowCounts(JobConfig job, int existing, int loaded) {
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
        String key = definition.job().getHandlerKey();
        if (key == null || key.isBlank()) {
            return;
        }
        JobHandler handler = handlers.find(key).orElse(null);
        if (handler == null) {
            result.warnings().add("handler_key " + key + " has no V2 handler yet; only the SQL load was done");
            return;
        }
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
