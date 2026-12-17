package com.ss.corp.map.recommendation.engine;

import com.ss.corp.map.recommendation.entity.RecommendationRuleConfig;
import com.ss.corp.map.recommendation.model.Reason;
import com.ss.corp.map.recommendation.model.ReasonType;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Writes the reason. When the mapping rows had evidence JSON and the rule's detailed template can be filled
 * completely from it, the reason is DETAILED; otherwise it is the rule's GENERIC text.
 *
 * <p>A placeholder is {key}: a key of the combined evidence (an array is joined with ", "), or one of
 * {targetName}, {targetType}, {driverType}, {driverIds}.
 */
@Component
public class ReasonBuilder {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z0-9_]+)}");

    public Reason build(AggregatedRecommendation recommendation, RecommendationRuleConfig rule) {
        Optional<String> detailed = recommendation.hasMappingEvidence()
                ? fill(rule.getDetailedReasonTemplate(), recommendation)
                : Optional.empty();
        return new Reason(
                detailed.orElse(rule.getReasonTemplate()),
                detailed.isPresent() ? ReasonType.DETAILED : ReasonType.GENERIC,
                rule.getRuleCode(),
                rule.getRelationshipPath(),
                recommendation.evidence());
    }

    /** The template with every placeholder filled, or empty if there is no template or a value is missing. */
    private Optional<String> fill(String template, AggregatedRecommendation recommendation) {
        if (template == null || template.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder text = new StringBuilder();
        while (matcher.find()) {
            Optional<String> value = value(matcher.group(1), recommendation);
            if (value.isEmpty()) {
                return Optional.empty();
            }
            matcher.appendReplacement(text, Matcher.quoteReplacement(value.get()));
        }
        matcher.appendTail(text);
        return Optional.of(text.toString());
    }

    private Optional<String> value(String key, AggregatedRecommendation recommendation) {
        return switch (key) {
            case "targetName" -> Optional.ofNullable(recommendation.targetName());
            case "targetType" -> Optional.of(recommendation.targetType());
            case "driverType" -> Optional.of(recommendation.driverType());
            case "driverIds" -> Optional.of(String.join(", ", recommendation.driverIds()));
            default -> render(recommendation.evidence().get(key));
        };
    }

    private Optional<String> render(JsonNode node) {
        if (node == null || node.isNull() || node.isObject()) {
            return Optional.empty();
        }
        if (node.isArray()) {
            List<String> items = new ArrayList<>();
            node.forEach(item -> items.add(item.asText()));
            return items.isEmpty() ? Optional.empty() : Optional.of(String.join(", ", items));
        }
        return Optional.of(node.asText());
    }
}
