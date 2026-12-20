package com.ss.corp.map.trans.v2.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.ss.corp.map.trans.v2.entity.ColumnConfig;
import com.ss.corp.map.trans.v2.entity.FilterConfig;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.JoinCondition;
import com.ss.corp.map.trans.v2.entity.JoinConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;

/**
 * Everything configured for one job, read fresh from the transformation_* tables before each run.
 * Aliases are compared case-insensitively ("LE" and "le" are the same source).
 */
public record JobDefinition(
        JobConfig job,
        List<SourceConfig> sources,
        List<ColumnConfig> columns,
        List<FilterConfig> filters,
        List<JoinConfig> joins,
        List<JoinCondition> joinConditions) {

    /** The job's code, e.g. LEGAL_ENTITY_MASTER_LOAD. */
    public String jobCode() {
        return job.getJobCode();
    }

    /** The one DRIVER source. It decides which rows exist; the others only add columns. */
    public SourceConfig driver() {
        return sources.stream()
                .filter(source -> "DRIVER".equals(source.getRole()))
                .findFirst()
                .orElseThrow(() -> TransformationException.config("Job " + jobCode() + " has no enabled DRIVER source"));
    }

    /** The source with this alias. */
    public SourceConfig source(String alias) {
        return sources.stream()
                .filter(source -> alias(source.getAlias()).equals(alias(alias)))
                .findFirst()
                .orElseThrow(() -> TransformationException.config("Job " + jobCode() + ": unknown source alias " + alias));
    }

    /** The driver first, then each joined source in join order. These are the sources the SQL reads. */
    public List<SourceConfig> sourcesInJoinOrder() {
        List<SourceConfig> ordered = new ArrayList<>();
        ordered.add(driver());
        for (JoinConfig join : joins) {
            ordered.add(source(join.getRightAlias()));
        }
        return ordered;
    }

    /**
     * The JOINED source that no join uses: a lookup table a handler reads (e.g. legal_entity_master for
     * LE parent/child, auditable_entity for AE attributes). Its schema and table come from source config.
     */
    public SourceConfig referenceSource() {
        List<String> joined = joins.stream().map(join -> alias(join.getRightAlias())).toList();
        List<SourceConfig> unjoined = sources.stream()
                .filter(source -> "JOINED".equals(source.getRole()) && !joined.contains(alias(source.getAlias())))
                .toList();
        if (unjoined.size() != 1) {
            throw TransformationException.config("Job " + jobCode() + " needs exactly one JOINED source without a join"
                    + " (the table its handler looks up), found " + unjoined.size());
        }
        return unjoined.getFirst();
    }

    /** The conditions of one join, in id order. */
    public List<JoinCondition> conditionsOf(JoinConfig join) {
        return joinConditions.stream()
                .filter(condition -> Objects.equals(condition.getJoinId(), join.getId()))
                .toList();
    }

    /** The column mapping of each business key column, in key order. */
    public List<ColumnConfig> keyColumns() {
        List<ColumnConfig> keys = new ArrayList<>();
        for (String key : job.getBusinessKeyColumns()) {
            keys.add(columns.stream()
                    .filter(column -> column.getTargetColumn().equals(key.trim()))
                    .findFirst()
                    .orElseThrow(() -> TransformationException.config("Business key " + key + " has no column mapping")));
        }
        return keys;
    }

    /** Lower-cased alias; a blank alias means the driver. */
    public String aliasOrDriver(String alias) {
        String value = alias(alias);
        return value.isEmpty() ? alias(driver().getAlias()) : value;
    }

    /** Aliases are case-insensitive in config and lower case in SQL. */
    public static String alias(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
