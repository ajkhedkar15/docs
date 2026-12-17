package com.ss.corp.map.recommendation.model;

import java.util.List;
import java.util.Map;

/** Recommendations for one AE, grouped by target type (LEGAL_ENTITY, APPLICATION, ...), each sorted by name. */
public record RecommendationResponse(
        String aeId,
        String aeInternalId,
        ExecutionMode mode,
        int totalCount,
        Map<String, List<RecommendedAttribute>> recommendations) {}
