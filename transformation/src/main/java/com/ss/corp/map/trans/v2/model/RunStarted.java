package com.ss.corp.map.trans.v2.model;

/** Returned when a run is started in the background. Follow it with GET /api/v2/transformations/runs/{tranId}. */
public record RunStarted(String jobCode, String tranId, String status) {
}
