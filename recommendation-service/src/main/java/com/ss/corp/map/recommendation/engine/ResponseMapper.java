package com.ss.corp.map.recommendation.engine;

import com.ss.corp.map.recommendation.entity.AeAttributeRecommendation;
import com.ss.corp.map.recommendation.model.AttributeType;
import com.ss.corp.map.recommendation.model.ExecutionMode;
import com.ss.corp.map.recommendation.model.Reason;
import com.ss.corp.map.recommendation.model.RecommendationResponse;
import com.ss.corp.map.recommendation.model.RecommendedAttribute;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Builds the API response: recommendations grouped by type (in screen order), each list sorted by name. */
@Component
@RequiredArgsConstructor
public class ResponseMapper {

    private static final Comparator<RecommendedAttribute> BY_NAME =
            Comparator.comparing(RecommendedAttribute::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                    .thenComparing(RecommendedAttribute::id);

    private final ObjectMapper objectMapper;

    public RecommendationResponse fromPreview(AeContext context, List<Recommendation> recommendations) {
        List<TypedAttribute> items = recommendations.stream()
                .map(r -> new TypedAttribute(r.targetType(),
                        new RecommendedAttribute(r.targetId(), r.targetName(), null, r.reason())))
                .toList();
        return response(context.aeId(), context.aeInternalId(), ExecutionMode.PREVIEW, items);
    }

    public RecommendationResponse fromStored(String aeId, String aeInternalId, ExecutionMode mode,
                                             List<AeAttributeRecommendation> rows) {
        List<TypedAttribute> items = rows.stream()
                .map(row -> new TypedAttribute(row.getAttrType(), new RecommendedAttribute(
                        row.getAttrId(),
                        row.getAttrName(),
                        row.getStatus(),
                        new Reason(row.getReasonText(), row.getReasonType(), row.getRuleCode(),
                                row.getRelationshipPath(), readJson(row.getEvidence())))))
                .toList();
        return response(aeId, aeInternalId, mode, items);
    }

    private RecommendationResponse response(String aeId, String aeInternalId, ExecutionMode mode,
                                            List<TypedAttribute> items) {
        Map<String, List<RecommendedAttribute>> byType = new LinkedHashMap<>();
        items.stream()
                .sorted(Comparator.comparingInt(item -> typeOrder(item.type())))
                .forEach(item -> byType.computeIfAbsent(item.type(), t -> new ArrayList<>()).add(item.attribute()));
        byType.values().forEach(list -> list.sort(BY_NAME));
        return new RecommendationResponse(aeId, aeInternalId, mode, items.size(), byType);
    }

    private static int typeOrder(String type) {
        return AttributeType.fromCode(type).map(Enum::ordinal).orElse(Integer.MAX_VALUE);
    }

    private JsonNode readJson(String json) {
        if (json == null) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored evidence is not valid JSON", e);
        }
    }

    private record TypedAttribute(String type, RecommendedAttribute attribute) {}
}
