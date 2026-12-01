package com.datapulse.ai.api.controller;

import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.RuleRecommendation;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort;
import com.datapulse.ai.core.services.DataQualityRecommendationService;
import com.datapulse.ai.security.AuthPrincipal;
import com.datapulse.ai.security.DatasetScope;
import com.datapulse.ai.security.SecurityUtils;
import com.datapulse.ai.shared.dto.RuleRecommendationResponse;
import com.datapulse.ai.shared.exception.ForbiddenException;
import com.datapulse.ai.shared.exception.ResourceNotFoundException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/recommendations")
public class RecommendationsController {

    private final DatasetRepository datasetRepository;
    private final DatasetSchemaRepositoryPort schemaRepositoryPort;
    private final DataQualityRecommendationService recommendationService;

    public RecommendationsController(
            DatasetRepository datasetRepository,
            DatasetSchemaRepositoryPort schemaRepositoryPort,
            DataQualityRecommendationService recommendationService) {
        this.datasetRepository = datasetRepository;
        this.schemaRepositoryPort = schemaRepositoryPort;
        this.recommendationService = recommendationService;
    }

    @GetMapping
    public ResponseEntity<List<RuleRecommendationResponse>> getAllRecommendations(
            @RequestParam(value = "versionId", required = false) UUID versionId) {

        if (versionId != null) {
            datasetRepository.findVersionById(versionId)
                    .orElseThrow(() -> new ResourceNotFoundException("DatasetVersion", versionId));
            if (!DatasetScope.canReadVersion(datasetRepository, SecurityUtils.currentUser(), versionId)) {
                throw new ForbiddenException("You do not have access to this dataset");
            }
            List<RuleRecommendation> rules = recommendationService.generateRecommendations(versionId);
            List<RuleRecommendationResponse> responses = rules.stream()
                    .map(this::mapToResponse)
                    .toList();
            return ResponseEntity.ok(responses);
        }

        AuthPrincipal user = SecurityUtils.currentUser();
        List<DatasetVersion> allVersions = DatasetScope.visibleVersions(datasetRepository, user);
        List<RuleRecommendationResponse> responses = new ArrayList<>();

        for (DatasetVersion v : allVersions) {
            if (schemaRepositoryPort.findByVersionId(v.id()).isPresent()) {
                List<RuleRecommendation> rules = recommendationService.generateRecommendations(v.id());
                for (RuleRecommendation r : rules) {
                    responses.add(mapToResponse(r));
                }
            }
        }

        return ResponseEntity.ok(responses);
    }

    private RuleRecommendationResponse mapToResponse(RuleRecommendation r) {
        return new RuleRecommendationResponse(
                r.id(),
                r.rule().columnName(),
                r.rule().ruleType(),
                r.rule().parameters(),
                r.explanation(),
                r.confidenceScore(),
                r.source().name(),
                r.generatedAt()
        );
    }
}
