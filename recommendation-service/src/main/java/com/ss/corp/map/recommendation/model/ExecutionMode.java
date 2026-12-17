package com.ss.corp.map.recommendation.model;

/**
 * PREVIEW: generate from the attributes in the request, change nothing.
 * PERSIST: generate from the AE's committed tags and save the result.
 * STORED: read what PERSIST saved last, without generating (GET endpoint).
 */
public enum ExecutionMode {
    PREVIEW,
    PERSIST,
    STORED
}
