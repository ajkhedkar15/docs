package com.ss.corp.map.recommendation.engine;

import com.ss.corp.map.recommendation.exception.BadRequestException;
import com.ss.corp.map.recommendation.exception.NotFoundException;
import com.ss.corp.map.recommendation.model.AttributeRef;
import com.ss.corp.map.recommendation.model.AttributeType;
import com.ss.corp.map.recommendation.model.ExecutionMode;
import com.ss.corp.map.recommendation.model.RecommendationRequest;
import com.ss.corp.map.recommendation.repository.AeTagRepository;
import com.ss.corp.map.recommendation.repository.AeTagRepository.CommittedTag;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Works out what the AE has now. PREVIEW: the selections in the request (the user may not have saved them).
 * PERSIST: the AE's committed tags, read under a lock on the AE, so stored recommendations always match
 * what is saved.
 */
@Component
@RequiredArgsConstructor
public class ContextResolver {

    private final AeTagRepository aeTagRepository;

    public AeContext resolve(RecommendationRequest request) {
        return switch (request.mode()) {
            case PREVIEW -> fromRequest(request);
            case PERSIST -> fromCommittedTags(request);
            case STORED -> throw new BadRequestException(
                    "mode STORED is read with GET /api/v1/recommendations/aes/{aeId}, not generated");
        };
    }

    private AeContext fromRequest(RecommendationRequest request) {
        if (request.attributes() == null) {
            throw new BadRequestException("attributes is required for mode " + ExecutionMode.PREVIEW);
        }
        Map<AttributeType, Set<String>> ids = new EnumMap<>(AttributeType.class);
        for (Map.Entry<String, List<AttributeRef>> entry : request.attributes().entrySet()) {
            AttributeType type = AttributeType.fromCode(entry.getKey())
                    .orElseThrow(() -> new BadRequestException("Unknown attribute type: " + entry.getKey()));
            Set<String> typeIds = ids.computeIfAbsent(type, t -> new LinkedHashSet<>());
            for (AttributeRef ref : entry.getValue()) {
                typeIds.add(ref.id());
            }
        }
        return new AeContext(request.aeId(), request.aeInternalId(), ids);
    }

    private AeContext fromCommittedTags(RecommendationRequest request) {
        aeTagRepository.lockAe(request.aeId());
        if (!aeTagRepository.aeExists(request.aeId())) {
            throw new NotFoundException("AE not found: " + request.aeId());
        }
        Map<AttributeType, Set<String>> ids = new EnumMap<>(AttributeType.class);
        for (CommittedTag tag : aeTagRepository.findActiveTags(request.aeId())) {
            AttributeType.fromTagKey(tag.attrType())
                    .ifPresent(type -> ids.computeIfAbsent(type, t -> new LinkedHashSet<>()).add(tag.attrId()));
        }
        return new AeContext(request.aeId(), request.aeInternalId(), ids);
    }
}
