package com.ss.corp.map.recommendation.repository;

import com.ss.corp.map.recommendation.entity.RecommendationRuleConfig;
import java.util.List;
import org.springframework.data.repository.Repository;

public interface RecommendationRuleConfigRepository extends Repository<RecommendationRuleConfig, String> {

    List<RecommendationRuleConfig> findByEnabledTrueOrderByRuleCode();
}
