package com.ss.corp.map.recommendation.model;

import jakarta.validation.constraints.NotBlank;

/** One attribute the AE has, e.g. { "id": "10001", "name": "Custody Operations" }. */
public record AttributeRef(@NotBlank String id, String name) {}
