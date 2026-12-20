package com.ss.corp.map.trans.v2.handler;

import java.util.List;

import com.ss.corp.map.trans.v2.model.RunResult.HandlerError;

/**
 * What a handler did.
 *
 * @param summary one line for the run's warnings, e.g. "edges=120, unresolvedChildren=3"
 * @param errors  rows to record in transformation_error (saved with the run's other error rows)
 */
public record HandlerResult(String summary, List<HandlerError> errors) {
}
