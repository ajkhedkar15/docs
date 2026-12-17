package com.ss.corp.map.recommendation.engine;

import com.ss.corp.map.recommendation.model.Reason;

/** A target attribute the engine recommends, with its reason. */
public record Recommendation(String targetType, String targetId, String targetName, Reason reason) {}
