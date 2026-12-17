package com.ss.corp.map.recommendation.engine;

import com.ss.corp.map.recommendation.entity.RecommendationRuleConfig;
import com.ss.corp.map.recommendation.repository.RecommendationRuleConfigRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** The enabled rules whose driver type the AE has. Adding a rule is a row in recommendation_rule_config. */
@Component
@RequiredArgsConstructor
public class RuleRegistry {

    private final RecommendationRuleConfigRepository ruleRepository;

    public List<RecommendationRuleConfig> applicableRules(AeContext context) {
        return ruleRepository.findByEnabledTrueOrderByRuleCode().stream()
                .filter(rule -> !context.idsOf(rule.getDriverAttrType()).isEmpty())
                .toList();
    }
}
