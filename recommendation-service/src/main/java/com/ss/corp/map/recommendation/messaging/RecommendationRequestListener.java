package com.ss.corp.map.recommendation.messaging;

import com.ss.corp.map.recommendation.engine.RecommendationEngine;
import com.ss.corp.map.recommendation.exception.NotFoundException;
import com.ss.corp.map.recommendation.model.ExecutionMode;
import com.ss.corp.map.recommendation.model.RecommendationRequest;
import io.awspring.cloud.sqs.annotation.SqsListener;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Asynchronous requests, for example after an AE's tags are saved. Always runs as PERSIST, through the same
 * engine as the REST endpoint. An unknown AE is logged and dropped; any other failure is rethrown so the
 * message is retried and, after the queue's limit, goes to its dead-letter queue.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "map.recommendation.sqs.enabled", havingValue = "true")
public class RecommendationRequestListener {

    static final String SYSTEM_USER = "RECOMMENDATION_SERVICE";

    private final RecommendationEngine engine;

    @SqsListener("${map.recommendation.sqs.queue}")
    public void onMessage(RecommendationRequest message) {
        RecommendationRequest request =
                new RecommendationRequest(message.aeId(), message.aeInternalId(), ExecutionMode.PERSIST, null);
        try {
            var response = engine.generate(request, SYSTEM_USER);
            log.info("Recommendations persisted for AE {}: {}", request.aeId(), response.totalCount());
        } catch (NotFoundException e) {
            log.warn("Recommendation request dropped: {}", e.getMessage());
        }
    }
}
