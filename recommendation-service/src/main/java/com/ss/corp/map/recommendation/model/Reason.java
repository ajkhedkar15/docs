package com.ss.corp.map.recommendation.model;

import com.fasterxml.jackson.databind.JsonNode;

/** Why an attribute is recommended: the text the user sees, the rule behind it and its evidence. */
public record Reason(
        String text, ReasonType reasonType, String ruleCode, String relationshipPath, JsonNode evidence) {}
