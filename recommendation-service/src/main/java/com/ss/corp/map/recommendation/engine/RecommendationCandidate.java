package com.ss.corp.map.recommendation.engine;

import com.fasterxml.jackson.databind.JsonNode;

/** One mapping row: this driver attribute points to this target attribute, with this evidence. */
public record RecommendationCandidate(
        String targetAttributeType,
        String targetAttributeId,
        String targetAttributeName,
        String ruleCode,
        String driverAttributeType,
        String driverAttributeId,
        JsonNode evidence) {}
