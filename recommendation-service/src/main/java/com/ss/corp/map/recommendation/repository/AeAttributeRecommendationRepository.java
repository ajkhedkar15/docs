package com.ss.corp.map.recommendation.repository;

import com.ss.corp.map.recommendation.entity.AeAttributeRecommendation;
import com.ss.corp.map.recommendation.model.RecommendationStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AeAttributeRecommendationRepository extends JpaRepository<AeAttributeRecommendation, UUID> {

    List<AeAttributeRecommendation> findByAeId(String aeId);

    List<AeAttributeRecommendation> findByAeIdAndStatusOrderByAttrTypeAscAttrNameAsc(
            String aeId, RecommendationStatus status);
}
