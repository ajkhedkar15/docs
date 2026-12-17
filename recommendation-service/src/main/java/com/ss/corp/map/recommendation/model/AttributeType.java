package com.ss.corp.map.recommendation.model;

import java.util.Arrays;
import java.util.Optional;

/**
 * The 11 attribute types. The name is the code this service uses (EST, LEGAL_ENTITY, ...); tagKey is the
 * attr_type stored in auditable_entity_attributes and used by the main API spec (est, legalEntity, ...).
 */
public enum AttributeType {
    EST("est"),
    RISK("risk"),
    LEGAL_ENTITY("legalEntity"),
    REGULATION("regulation"),
    THIRD_PARTY("thirdParty"),
    APPLICATION("application"),
    MODEL("model"),
    RISK_UNIT("archerRiskUnit"),
    COST_CENTER("costCenter"),
    LOCATION("location"),
    PRODUCT("product");

    private final String tagKey;

    AttributeType(String tagKey) {
        this.tagKey = tagKey;
    }

    public String tagKey() {
        return tagKey;
    }

    public static Optional<AttributeType> fromCode(String code) {
        return Arrays.stream(values()).filter(t -> t.name().equals(code)).findFirst();
    }

    public static Optional<AttributeType> fromTagKey(String tagKey) {
        return Arrays.stream(values()).filter(t -> t.tagKey.equals(tagKey)).findFirst();
    }
}
