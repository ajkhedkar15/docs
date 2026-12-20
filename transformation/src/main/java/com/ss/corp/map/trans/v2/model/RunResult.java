package com.ss.corp.map.trans.v2.model;

import java.util.List;
import java.util.Map;

/**
 * What one run did.
 *
 * @param existingRows   active target rows before the run
 * @param inserted       new rows
 * @param updated        rows whose values changed or that were re-activated
 * @param unchanged      rows confirmed as they were
 * @param reactivated    previously inactive rows made active again (part of updated)
 * @param deactivated    rows set inactive by SYNC because they are no longer in the source
 * @param deleted        rows removed by FULL_RELOAD before reloading
 * @param snapshots      snapshot used per source alias, e.g. {le=2026-12-07}
 * @param duplicateKeys  keys that had more than one different source row (first one loaded)
 * @param rejectedRows   source rows skipped because their business key is blank
 * @param warnings       anything the user should know, e.g. a handler that was not run
 * @param handlerErrors  rows a handler wants recorded in transformation_error, e.g. UNMATCHED children
 * @param dryRun         true when everything was rolled back
 */
public record RunResult(
        int existingRows,
        int inserted,
        int updated,
        int unchanged,
        int reactivated,
        int deactivated,
        int deleted,
        Map<String, String> snapshots,
        Sample<String> duplicateKeys,
        Sample<RejectedRow> rejectedRows,
        List<String> warnings,
        List<HandlerError> handlerErrors,
        boolean dryRun) {

    /** Rows this run wrote (inserted + updated + unchanged). */
    public int loaded() {
        return inserted + updated + unchanged;
    }

    /** A source row that was not loaded because its business key is blank. */
    public record RejectedRow(String businessKey, String sourceRow) {
    }

    /** One problem a handler found, saved as a transformation_error row. */
    public record HandlerError(String errorType, String businessKey, String detail) {
    }

    /** The first rows of a list, plus how many there are in total. */
    public record Sample<T>(int total, List<T> rows) {

        /** An empty sample. */
        public static <T> Sample<T> none() {
            return new Sample<>(0, List.of());
        }
    }
}
