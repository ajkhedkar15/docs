package com.ss.corp.map.recommendation.web;

import com.ss.corp.map.recommendation.engine.RecommendationEngine;
import com.ss.corp.map.recommendation.model.RecommendationRequest;
import com.ss.corp.map.recommendation.model.RecommendationResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The two endpoints of the recommendation API (api/openapi.yml). */
@RestController
@RequestMapping("/api/v1/recommendations")
@RequiredArgsConstructor
public class RecommendationController {

    private final RecommendationEngine engine;

    /** PREVIEW or PERSIST. */
    @PostMapping("/generate")
    public RecommendationResponse generate(
            @Valid @RequestBody RecommendationRequest request, @RequestHeader("X-User-Id") String userId) {
        return engine.generate(request, userId);
    }

    /** STORED: the AE's current (PENDING) recommendations, without generating. */
    @GetMapping("/aes/{aeId}")
    public RecommendationResponse stored(@PathVariable String aeId) {
        return engine.stored(aeId);
    }
}
