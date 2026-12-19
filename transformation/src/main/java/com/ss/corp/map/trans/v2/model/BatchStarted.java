package com.ss.corp.map.trans.v2.model;

import java.util.List;

/** Returned when a batch is started: the jobs that will run, in this order. */
public record BatchStarted(String jobType, List<String> jobOrder) {
}
