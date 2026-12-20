package com.ss.corp.map.trans.v2.model;

import java.util.List;

/**
 * The business logic of one job, read from config and written for people.
 * Returned by GET /api/v2/transformations/jobs/{jobCode}/logic. Nothing is run to build it.
 */
public record JobLogic(
        String jobCode,
        String jobType,
        String target,
        List<String> businessKey,
        String loadMode,
        String loadModeMeaning,
        List<Source> sources,
        List<Join> joins,
        List<String> filters,
        List<Column> columns,
        List<String> dependsOn,
        String handler,
        List<String> steps) {

    /** One table the job reads. */
    public record Source(String alias, String table, String role, String rows) {
    }

    /** One join, in the order it is applied. */
    public record Join(int order, String type, String join, List<String> on) {
    }

    /** One target column and where its value comes from. */
    public record Column(String target, String source, String rule) {
    }
}
