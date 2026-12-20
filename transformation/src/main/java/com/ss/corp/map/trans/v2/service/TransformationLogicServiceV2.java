package com.ss.corp.map.trans.v2.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import com.ss.corp.map.trans.v2.entity.ColumnConfig;
import com.ss.corp.map.trans.v2.entity.FilterConfig;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.JoinCondition;
import com.ss.corp.map.trans.v2.entity.JoinConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.handler.JobHandlerRegistry;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.JobLogic;

import lombok.RequiredArgsConstructor;

/**
 * Explains a job in plain English, straight from its config. Reads config only; never touches data.
 * The steps follow the same order as JobRunner.runSteps.
 */
@Service
@RequiredArgsConstructor
public class TransformationLogicServiceV2 {

    private final TransformationConfigServiceV2 config;
    private final JobHandlerRegistry handlers;

    /** The business logic of one job: what it reads, how it joins and filters, how each column is built, the steps. */
    public JobLogic describe(String jobCode) {
        return describe(config.loadDefinition(jobCode), config.dependenciesOf(jobCode));
    }

    /** Builds the logic from an already loaded definition. Public so it can be tested without a database. */
    public JobLogic describe(JobDefinition definition, List<String> dependsOn) {
        JobConfig job = definition.job();
        return new JobLogic(job.getJobCode(), job.getJobType(), target(job), businessKey(job), job.getLoadMode(),
                loadModeMeaning(job.getLoadMode()),
                definition.sourcesInJoinOrder().stream().map(this::source).toList(),
                definition.joins().stream().map(join -> join(definition, join)).toList(),
                definition.filters().stream().map(this::filter).toList(),
                definition.columns().stream().map(column -> column(definition, column)).toList(),
                dependsOn, job.getHandlerKey(), steps(definition));
    }

    /**
     * The steps of a run, in order. Each step method returns one sentence, or null when it does not apply.
     * KEEP IN SYNC with JobRunner.runSteps: when a step is added, removed or moved there, change it here too.
     */
    private List<String> steps(JobDefinition definition) {
        List<String> steps = new ArrayList<>();
        Stream.of(lockStep(definition), readSourcesStep(definition), filterStep(definition), joinStep(definition),
                        keyCheckStep(definition), clearTargetStep(definition), loadStep(definition),
                        safetyCheckStep(definition), deactivateStep(definition), handlerStep(definition))
                .filter(Objects::nonNull)
                .forEach(step -> steps.add((steps.size() + 1) + ". " + step));
        return steps;
    }

    // ---------------------------------------------------------------------------------
    // Steps (same order as JobRunner.runSteps)
    // ---------------------------------------------------------------------------------

    /** 1. Only one run of a job at a time. */
    private String lockStep(JobDefinition definition) {
        return "Lock " + definition.jobCode() + " so only one run happens at a time. Everything below runs in one"
                + " transaction: if any step fails, nothing is changed.";
    }

    /** 2. Which rows of each source are read. An empty driver stops the run. */
    private String readSourcesStep(JobDefinition definition) {
        List<String> reads = definition.sourcesInJoinOrder().stream()
                .map(source -> source.getAlias() + " = " + table(source) + " (" + rows(source) + ")")
                .toList();
        return "Read " + String.join("; ", reads) + ". If the driver " + definition.driver().getAlias()
                + " has no rows, stop.";
    }

    /** 3. Which rows are kept. Skipped when the job has no filters. */
    private String filterStep(JobDefinition definition) {
        if (definition.filters().isEmpty()) {
            return null;
        }
        List<String> filters = definition.filters().stream().map(this::filter).toList();
        return "Keep only rows where " + String.join(" and ", filters) + ".";
    }

    /** 4. How the sources are joined. Skipped when the job reads one source. */
    private String joinStep(JobDefinition definition) {
        if (definition.joins().isEmpty()) {
            return null;
        }
        List<String> joins = definition.joins().stream().map(join -> joinSentence(definition, join)).toList();
        return "Join " + String.join("; then ", joins) + ".";
    }

    /** 5. Blank and duplicate business keys. Both are reported, neither stops the run. */
    private String keyCheckStep(JobDefinition definition) {
        String key = String.join(" + ", businessKey(definition.job()));
        String order = definition.job().getLatestRowOrder();
        String pick = order == null || order.isBlank() ? "the first row" : "the first row by " + order.trim();
        return "Skip rows with a blank " + key + " and report them. If the same " + key + " has more than one different"
                + " row, report it and load " + pick + ".";
    }

    /** 6. FULL_RELOAD only: empty the target before loading. */
    private String clearTargetStep(JobDefinition definition) {
        if (!"FULL_RELOAD".equals(definition.job().getLoadMode())) {
            return null;
        }
        return "Delete all rows in " + target(definition.job()) + " (undone if a later step fails).";
    }

    /** 7. The load itself. Skipped for load_mode HANDLER: the handler writes the target. */
    private String loadStep(JobDefinition definition) {
        JobConfig job = definition.job();
        if (handlerWritesTarget(job)) {
            return null;
        }
        String key = String.join(" + ", businessKey(job));
        String how = "FULL_RELOAD".equals(job.getLoadMode())
                ? "Insert one row per " + key + " into " + target(job)
                : "Insert new rows and update changed rows in " + target(job) + ", matched on " + key;
        return how + ", building " + definition.columns().size() + " columns as listed in columns.";
    }

    /** 8. Checks after the load. A failed check rolls everything back, so a bad feed never wipes good data. */
    private String safetyCheckStep(JobDefinition definition) {
        JobConfig job = definition.job();
        if (handlerWritesTarget(job)) {
            return null;
        }
        List<String> checks = new ArrayList<>();
        if (!"UPSERT".equals(job.getLoadMode())) {
            checks.add("the load gives 0 rows while the target has data");
        }
        if (job.getMinRowCount() != null && job.getMinRowCount() > 0) {
            checks.add("fewer than " + job.getMinRowCount() + " rows are loaded");
        }
        if (job.getMaxDropPercent() != null) {
            checks.add("the row count drops by more than " + job.getMaxDropPercent().stripTrailingZeros().toPlainString() + "%");
        }
        return checks.isEmpty() ? null : "Roll back and keep the old data if " + String.join(", or ", checks) + ".";
    }

    /** 9. SYNC only: rows no longer in the source are marked inactive, not deleted. */
    private String deactivateStep(JobDefinition definition) {
        if (!"SYNC".equals(definition.job().getLoadMode())) {
            return null;
        }
        JobConfig job = definition.job();
        String status = job.getInactiveStatusColumn() == null || job.getInactiveStatusColumn().isBlank() ? ""
                : " and set " + job.getInactiveStatusColumn() + " to '" + job.getInactiveStatusValue() + "'";
        return "Mark rows in " + target(job) + " that this run did not load as inactive" + status + ".";
    }

    /** 10. Optional extra Java step after the load, in the same transaction. */
    private String handlerStep(JobDefinition definition) {
        String key = definition.job().getHandlerKey();
        if (key == null || key.isBlank()) {
            return null;
        }
        if (handlerWritesTarget(definition.job())) {
            return "Handler " + key + " writes " + target(definition.job()) + " from the rows above (load_mode HANDLER)"
                    + (handlers.find(key).isPresent() ? "." : ", but it has no V2 handler yet, so the run fails.");
        }
        return handlers.find(key).isPresent()
                ? "Run handler " + key + " for the rules that config can't express."
                : "Handler " + key + " is configured but has no V2 handler yet, so this step is skipped.";
    }

    // ---------------------------------------------------------------------------------
    // Parts of the response
    // ---------------------------------------------------------------------------------

    /** One source: alias, table, role and which rows are read. */
    private JobLogic.Source source(SourceConfig source) {
        return new JobLogic.Source(source.getAlias(), table(source), source.getRole(), rows(source));
    }

    /** One join: order, type, "LE LEFT JOIN MSI_LE" and its conditions. */
    private JobLogic.Join join(JobDefinition definition, JoinConfig join) {
        List<String> on = definition.conditionsOf(join).stream().map(condition -> condition(join, condition)).toList();
        return new JobLogic.Join(join.getJoinOrdinal(), join.getJoinType(),
                join.getLeftAlias() + " " + join.getJoinType() + " JOIN " + join.getRightAlias(), on);
    }

    /** One column: target column, source column (null for a constant) and its rule. */
    private JobLogic.Column column(JobDefinition definition, ColumnConfig column) {
        boolean constant = "CONSTANT".equalsIgnoreCase(column.getTransform());
        String alias = column.getSourceAlias() == null || column.getSourceAlias().isBlank()
                ? definition.driver().getAlias() : column.getSourceAlias();
        return new JobLogic.Column(column.getTargetColumn(), constant ? null : alias + "." + column.getSourceColumn(),
                rule(column));
    }

    /** The join in one sentence, e.g. "MSI_LE to LE on ..., a LEFT join, so LE rows without a match are kept". */
    private String joinSentence(JobDefinition definition, JoinConfig join) {
        List<String> on = definition.conditionsOf(join).stream().map(condition -> condition(join, condition)).toList();
        boolean left = "LEFT".equalsIgnoreCase(join.getJoinType());
        String keeps = left ? "are kept" : "are dropped";
        return join.getRightAlias() + " to " + join.getLeftAlias() + " on " + String.join(" and ", on)
                + (left ? ", a LEFT join, so " : ", an INNER join, so ") + join.getLeftAlias() + " rows without a match " + keeps;
    }

    // ---------------------------------------------------------------------------------
    // Config values in words
    // ---------------------------------------------------------------------------------

    /** What each load mode does to the target. */
    static String loadModeMeaning(String loadMode) {
        return switch (String.valueOf(loadMode)) {
            case "FULL_RELOAD" -> "Delete every row in the target, then insert the new rows.";
            case "SYNC" -> "Insert new rows, update changed rows, and mark rows no longer in the source as inactive.";
            case "UPSERT" -> "Insert new rows and update changed rows. Rows missing from the source are left as they are.";
            default -> "Unknown load mode";
        };
    }

    /** Which rows of a source are read, from latest_mode. */
    private static String rows(SourceConfig source) {
        return switch (String.valueOf(source.getLatestMode())) {
            case "COMPLETE_SNAPSHOT" -> "latest " + source.getSnapshotColumn() + " only";
            case "PER_KEY_LATEST" -> "latest " + source.getSnapshotColumn() + " for each " + source.getBusinessKeyColumn();
            case "ALL_ROWS" -> "all rows";
            default -> source.getLatestMode();
        };
    }

    /** One filter, e.g. "LE.company_status = 'ACTIVE' (ignoring case)". Values are always trimmed first. */
    private String filter(FilterConfig filter) {
        String column = filter.getSourceAlias() + "." + filter.getSourceColumn();
        String values = filter.getFilterValues() == null ? ""
                : String.join(", ", Arrays.stream(filter.getFilterValues()).map(value -> "'" + value + "'").toList());
        String text = switch (String.valueOf(filter.getOperator()).toUpperCase()) {
            case "EQ" -> column + " = " + values;
            case "NE" -> column + " is not " + values;
            case "LIKE" -> column + " like " + values;
            case "IN" -> column + " is one of (" + values + ")";
            case "NOT_IN" -> column + " is empty or not one of (" + values + ")";
            case "IS_NULL" -> column + " is null";
            case "IS_NOT_NULL" -> column + " is not null";
            case "IS_BLANK" -> column + " is blank";
            case "IS_NOT_BLANK" -> column + " is not blank";
            default -> column + " " + filter.getOperator() + " " + values;
        };
        return filter.isCaseInsensitive() ? text + " (ignoring case)" : text;
    }

    /** One join condition, e.g. "LE.oracle_internal_number = MSI_LE.legal_entity_code (trimmed)". */
    private static String condition(JoinConfig join, JoinCondition condition) {
        String how = switch (String.valueOf(condition.getNormalize()).toUpperCase()) {
            case "TRIM", "TEXT" -> " (compared as trimmed text)";
            case "TRIM_UPPER", "TRIM_LOWER" -> " (trimmed, ignoring case)";
            case "LIST" -> " (each side read as a list, left as " + format(condition.getLeftFormat()) + ", right as "
                    + format(condition.getRightFormat()) + ", ignoring case; any shared value matches)";
            default -> "";
        };
        return join.getLeftAlias() + "." + condition.getLeftColumn() + " = " + join.getRightAlias() + "."
                + condition.getRightColumn() + how;
    }

    /** left_format / right_format in words; blank means VALUE. */
    private static String format(String format) {
        return format == null || format.isBlank() ? "VALUE" : format.trim().toUpperCase();
    }

    /** How a column value is built, from column_config.transform. */
    private static String rule(ColumnConfig column) {
        return switch (String.valueOf(column.getTransform()).toUpperCase()) {
            case "DIRECT" -> "copied as is";
            case "TRIM" -> "trimmed";
            case "NULLIF_EMPTY" -> "trimmed; blank becomes null";
            case "UPPER" -> "trimmed and upper-cased";
            case "LOWER" -> "trimmed and lower-cased";
            case "REMOVE_COMMAS" -> "trimmed, commas removed";
            case "YES_NO" -> "'Yes' when the value is YES (any case), otherwise 'No'";
            case "CONSTANT" -> "always '" + column.getConstantValue() + "'";
            case "NOT_BLANK" -> "true when the source has a value, otherwise false";
            case "SPLIT_ARRAY" -> "split on commas into a list, each value trimmed, blanks dropped";
            case "FALLBACK" -> "trimmed; when blank, " + column.getConstantValue() + " is used instead";
            case "EVIDENCE" -> column.getConstantValue() + " plus \"count\": the number of distinct "
                    + column.getSourceColumn() + " values behind the row (rows are grouped by the business key)";
            default -> column.getTransform();
        };
    }

    /** True for load_mode HANDLER, where the handler (not the engine) writes the target. */
    private static boolean handlerWritesTarget(JobConfig job) {
        return "HANDLER".equals(job.getLoadMode());
    }

    /** schema.table of the target. */
    private static String target(JobConfig job) {
        return job.getTargetSchema() + "." + job.getTargetTable();
    }

    /** schema.table of a source. */
    private static String table(SourceConfig source) {
        return source.getSourceSchema() + "." + source.getSourceTable();
    }

    /** Business key columns, trimmed. */
    private static List<String> businessKey(JobConfig job) {
        return job.getBusinessKeyColumns() == null ? List.of()
                : Arrays.stream(job.getBusinessKeyColumns()).map(String::trim).toList();
    }
}
