package com.ss.corp.map.recommendation.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;

/**
 * Body of POST /api/v1/recommendations/generate, and of the SQS message.
 *
 * @param attributes the AE's current selections by type (EST, LEGAL_ENTITY, RISK_UNIT, ...). Required for
 *     PREVIEW. Ignored for PERSIST, which always reads the AE's committed tags.
 */
public record RecommendationRequest(
        @NotBlank String aeId,
        String aeInternalId,
        @NotNull ExecutionMode mode,
        Map<String, List<@Valid AttributeRef>> attributes) {}
