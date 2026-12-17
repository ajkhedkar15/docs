package com.ss.corp.map.recommendation.engine;

import com.ss.corp.map.recommendation.model.AttributeType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Combines candidates by (target type, target id), and drops targets the AE already has.
 *
 * <p>The combined evidence starts with the driver ids ("estId": "10001" for one EST, "estIds": [...] for
 * more), then merges each mapping row's evidence key by key: numbers are added up (employeeCount), arrays
 * are joined without duplicates (employees), and other values are kept once (an array when the rows
 * disagree). With one mapping row the evidence is that row's JSON as stored.
 */
@Component
@RequiredArgsConstructor
public class RecommendationAggregator {

    private final ObjectMapper objectMapper;

    public List<AggregatedRecommendation> aggregate(List<RecommendationCandidate> candidates, AeContext context) {
        Map<String, List<RecommendationCandidate>> byTarget = new LinkedHashMap<>();
        for (RecommendationCandidate candidate : candidates) {
            if (context.has(candidate.targetAttributeType(), candidate.targetAttributeId())) {
                continue;
            }
            String key = candidate.targetAttributeType() + "|" + candidate.targetAttributeId();
            byTarget.computeIfAbsent(key, k -> new ArrayList<>()).add(candidate);
        }
        return byTarget.values().stream().map(this::combine).toList();
    }

    private AggregatedRecommendation combine(List<RecommendationCandidate> group) {
        RecommendationCandidate first = group.get(0);
        Set<String> driverIds = new LinkedHashSet<>();
        List<JsonNode> evidences = new ArrayList<>();
        for (RecommendationCandidate candidate : group) {
            driverIds.add(candidate.driverAttributeId());
            if (candidate.evidence() != null && candidate.evidence().isObject() && !candidate.evidence().isEmpty()) {
                evidences.add(candidate.evidence());
            }
        }
        ObjectNode evidence = objectMapper.createObjectNode();
        String driverKey = AttributeType.fromCode(first.driverAttributeType()).map(AttributeType::tagKey).orElse("driver");
        putDriverIds(evidence, driverKey, List.copyOf(driverIds));
        mergeInto(evidence, evidences, Set.of(driverKey + "Id", driverKey + "Ids"));
        return new AggregatedRecommendation(
                first.targetAttributeType(),
                first.targetAttributeId(),
                first.targetAttributeName(),
                first.ruleCode(),
                first.driverAttributeType(),
                List.copyOf(driverIds),
                evidence,
                !evidences.isEmpty());
    }

    private void putDriverIds(ObjectNode evidence, String key, List<String> driverIds) {
        if (driverIds.size() == 1) {
            evidence.put(key + "Id", driverIds.get(0));
        } else {
            ArrayNode ids = evidence.putArray(key + "Ids");
            driverIds.forEach(ids::add);
        }
    }

    /** Merges the rows' evidence; the driver id keys are skipped, because they are already set from the rows. */
    private void mergeInto(ObjectNode target, List<JsonNode> evidences, Set<String> driverIdKeys) {
        Map<String, List<JsonNode>> valuesByKey = new LinkedHashMap<>();
        for (JsonNode evidence : evidences) {
            evidence.fields().forEachRemaining(field -> {
                if (!driverIdKeys.contains(field.getKey())) {
                    valuesByKey.computeIfAbsent(field.getKey(), k -> new ArrayList<>()).add(field.getValue());
                }
            });
        }
        valuesByKey.forEach((key, values) -> target.set(key, merge(values)));
    }

    private JsonNode merge(List<JsonNode> values) {
        if (values.size() == 1) {
            return values.get(0);
        }
        if (values.stream().allMatch(JsonNode::isIntegralNumber)) {
            return objectMapper.getNodeFactory().numberNode(values.stream().mapToLong(JsonNode::asLong).sum());
        }
        if (values.stream().allMatch(JsonNode::isNumber)) {
            return objectMapper.getNodeFactory().numberNode(values.stream().mapToDouble(JsonNode::asDouble).sum());
        }
        Set<JsonNode> distinct = new LinkedHashSet<>();
        for (JsonNode value : values) {
            if (value.isArray()) {
                value.forEach(distinct::add);
            } else {
                distinct.add(value);
            }
        }
        if (distinct.size() == 1 && values.stream().noneMatch(JsonNode::isArray)) {
            return distinct.iterator().next();
        }
        ArrayNode merged = objectMapper.createArrayNode();
        distinct.forEach(merged::add);
        return merged;
    }
}
