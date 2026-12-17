package com.ss.corp.map.recommendation.model;

import com.fasterxml.jackson.annotation.JsonInclude;

/** One recommended attribute. status is null in PREVIEW, because nothing is stored. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RecommendedAttribute(String id, String name, RecommendationStatus status, Reason reason) {}
