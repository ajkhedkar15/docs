package com.ss.corp.map.trans.v2.handler;

import java.util.List;

import com.ss.corp.map.trans.v2.model.RunResult.HandlerError;

/**
 * What a handler did.
 *
 * @param summary     one line for the run's warnings, e.g. "edges=120, unresolvedChildren=3"
 * @param errors      rows to record in transformation_error (saved with the run's other error rows)
 * @param inserted    rows the handler inserted (only used for load_mode HANDLER, where the handler writes the target)
 * @param updated     rows the handler changed
 * @param unchanged   rows the handler found already up to date
 * @param deactivated rows the handler marked inactive
 */
public record HandlerResult(String summary, List<HandlerError> errors,
        int inserted, int updated, int unchanged, int deactivated) {

    /** For a handler that runs after the engine's load and has no counts of its own. */
    public HandlerResult(String summary, List<HandlerError> errors) {
        this(summary, errors, 0, 0, 0, 0);
    }
}
