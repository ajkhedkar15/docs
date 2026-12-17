package com.ss.corp.map.recommendation.engine;

import com.ss.corp.map.recommendation.model.AttributeType;
import java.util.Map;
import java.util.Set;

/** The AE and the attribute ids it has now, by type. Drivers come from here, and so do the exclusions. */
public record AeContext(String aeId, String aeInternalId, Map<AttributeType, Set<String>> attributeIds) {

    public Set<String> idsOf(String typeCode) {
        return AttributeType.fromCode(typeCode).map(t -> attributeIds.getOrDefault(t, Set.of())).orElse(Set.of());
    }

    public boolean has(String typeCode, String id) {
        return idsOf(typeCode).contains(id);
    }
}
