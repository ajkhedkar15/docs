package com.ss.corp.map.recommendation.model;

/** Lifecycle of a stored recommendation. Only PENDING ones are shown as "Suggested to Add". */
public enum RecommendationStatus {
    PENDING,
    ACCEPTED,
    REJECTED,
    SUPERSEDED
}
