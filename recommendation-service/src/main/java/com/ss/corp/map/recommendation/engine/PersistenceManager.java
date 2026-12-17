package com.ss.corp.map.recommendation.engine;

import com.ss.corp.map.recommendation.entity.AeAttributeRecommendation;
import com.ss.corp.map.recommendation.model.RecommendationStatus;
import com.ss.corp.map.recommendation.repository.AeAttributeRecommendationRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Brings the stored recommendations of one AE in line with a fresh PERSIST run:
 * <ul>
 *   <li>new eligible recommendation: insert as PENDING</li>
 *   <li>still eligible and PENDING (or SUPERSEDED earlier): refresh name, reason and evidence, PENDING</li>
 *   <li>REJECTED or ACCEPTED: keep the review decision, change nothing</li>
 *   <li>PENDING but no longer eligible (mapping gone, or the AE has it tagged now): SUPERSEDED</li>
 * </ul>
 * Runs inside the caller's transaction, which holds the AE lock.
 */
@Component
@RequiredArgsConstructor
public class PersistenceManager {

    private final AeAttributeRecommendationRepository recommendationRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public List<AeAttributeRecommendation> sync(AeContext context, List<Recommendation> recommendations, String user) {
        Instant now = Instant.now(clock);
        Map<String, AeAttributeRecommendation> existing = new HashMap<>();
        for (AeAttributeRecommendation row : recommendationRepository.findByAeId(context.aeId())) {
            existing.put(key(row.getAttrType(), row.getAttrId()), row);
        }

        for (Recommendation recommendation : recommendations) {
            AeAttributeRecommendation row = existing.remove(key(recommendation.targetType(), recommendation.targetId()));
            if (row == null) {
                row = AeAttributeRecommendation.create(
                        context.aeId(), recommendation.targetType(), recommendation.targetId(), user, now);
                refresh(row, context, recommendation, user, now);
                recommendationRepository.save(row);
            } else if (row.getStatus() == RecommendationStatus.PENDING
                    || row.getStatus() == RecommendationStatus.SUPERSEDED) {
                refresh(row, context, recommendation, user, now);
            }
        }

        for (AeAttributeRecommendation obsolete : existing.values()) {
            if (obsolete.getStatus() == RecommendationStatus.PENDING) {
                obsolete.setStatus(RecommendationStatus.SUPERSEDED);
                obsolete.setModifiedOn(now);
                obsolete.setModifiedBy(user);
            }
        }
        recommendationRepository.flush();
        return stored(context.aeId());
    }

    public List<AeAttributeRecommendation> stored(String aeId) {
        return recommendationRepository.findByAeIdAndStatusOrderByAttrTypeAscAttrNameAsc(
                aeId, RecommendationStatus.PENDING);
    }

    private void refresh(AeAttributeRecommendation row, AeContext context, Recommendation recommendation,
                         String user, Instant now) {
        row.setAeInternalId(context.aeInternalId());
        row.setAttrName(recommendation.targetName());
        row.setStatus(RecommendationStatus.PENDING);
        row.setRuleCode(recommendation.reason().ruleCode());
        row.setRelationshipPath(recommendation.reason().relationshipPath());
        row.setReasonType(recommendation.reason().reasonType());
        row.setReasonText(recommendation.reason().text());
        row.setEvidence(toJson(recommendation));
        row.setModifiedOn(now);
        row.setModifiedBy(user);
    }

    private String toJson(Recommendation recommendation) {
        try {
            return objectMapper.writeValueAsString(recommendation.reason().evidence());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Evidence can't be written as JSON", e);
        }
    }

    private static String key(String type, String id) {
        return type + "|" + id;
    }
}
