package com.ss.corp.map.recommendation.engine;

import com.ss.corp.map.recommendation.entity.AeAttributeRecommendation;
import com.ss.corp.map.recommendation.entity.RecommendationRuleConfig;
import com.ss.corp.map.recommendation.exception.NotFoundException;
import com.ss.corp.map.recommendation.model.ExecutionMode;
import com.ss.corp.map.recommendation.model.RecommendationRequest;
import com.ss.corp.map.recommendation.model.RecommendationResponse;
import com.ss.corp.map.recommendation.repository.AeTagRepository;
import com.ss.corp.map.recommendation.repository.GenericMappingExecutor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The one engine behind the REST endpoint and the SQS listener. Every rule runs through the same steps; the
 * rules differ only in their config row.
 */
@Service
@RequiredArgsConstructor
public class RecommendationEngine {

    private final ContextResolver contextResolver;
    private final RuleRegistry ruleRegistry;
    private final GenericMappingExecutor mappingExecutor;
    private final RecommendationAggregator aggregator;
    private final ReasonBuilder reasonBuilder;
    private final PersistenceManager persistenceManager;
    private final ResponseMapper responseMapper;
    private final AeTagRepository aeTagRepository;

    /** PREVIEW returns the recommendations; PERSIST also saves them and returns what is stored. */
    @Transactional
    public RecommendationResponse generate(RecommendationRequest request, String user) {
        AeContext context = contextResolver.resolve(request);
        List<Recommendation> recommendations = recommend(context);
        if (request.mode() == ExecutionMode.PREVIEW) {
            return responseMapper.fromPreview(context, recommendations);
        }
        List<AeAttributeRecommendation> stored = persistenceManager.sync(context, recommendations, user);
        return responseMapper.fromStored(context.aeId(), context.aeInternalId(), ExecutionMode.PERSIST, stored);
    }

    /** STORED: what the last PERSIST saved (PENDING only), without generating. */
    @Transactional(readOnly = true)
    public RecommendationResponse stored(String aeId) {
        if (!aeTagRepository.aeExists(aeId)) {
            throw new NotFoundException("AE not found: " + aeId);
        }
        List<AeAttributeRecommendation> rows = persistenceManager.stored(aeId);
        String aeInternalId = rows.isEmpty() ? null : rows.get(0).getAeInternalId();
        return responseMapper.fromStored(aeId, aeInternalId, ExecutionMode.STORED, rows);
    }

    private List<Recommendation> recommend(AeContext context) {
        List<RecommendationRuleConfig> rules = ruleRegistry.applicableRules(context);
        Map<String, RecommendationRuleConfig> rulesByCode =
                rules.stream().collect(Collectors.toMap(RecommendationRuleConfig::getRuleCode, Function.identity()));

        List<RecommendationCandidate> candidates = new ArrayList<>();
        for (RecommendationRuleConfig rule : rules) {
            candidates.addAll(mappingExecutor.findCandidates(rule, context.idsOf(rule.getDriverAttrType())));
        }
        return aggregator.aggregate(candidates, context).stream()
                .map(a -> new Recommendation(a.targetType(), a.targetId(), a.targetName(),
                        reasonBuilder.build(a, rulesByCode.get(a.ruleCode()))))
                .toList();
    }
}
