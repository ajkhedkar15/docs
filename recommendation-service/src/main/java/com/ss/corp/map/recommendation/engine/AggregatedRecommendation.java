package com.ss.corp.map.recommendation.engine;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/**
 * One target attribute after the candidates for it are combined.
 *
 * @param driverIds the driver attributes that point to it, in the order found
 * @param evidence the combined evidence (see {@link RecommendationAggregator})
 * @param hasMappingEvidence true when at least one mapping row had evidence JSON
 */
public record AggregatedRecommendation(
        String targetType,
        String targetId,
        String targetName,
        String ruleCode,
        String driverType,
        List<String> driverIds,
        ObjectNode evidence,
        boolean hasMappingEvidence) {}
