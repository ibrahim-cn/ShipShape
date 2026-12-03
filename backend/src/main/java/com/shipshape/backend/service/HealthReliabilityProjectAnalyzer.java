package com.shipshape.backend.service;

import com.shipshape.backend.dto.ProjectContext;
import org.springframework.stereotype.Component;

@Component("HEALTH_RELIABILITY")
public class HealthReliabilityProjectAnalyzer implements ProjectAnalyzer.WithInventory {
    private static final String CATEGORY = "HEALTH_RELIABILITY";

    private final HealthReliabilityAnalysisService analysisService;

    public HealthReliabilityProjectAnalyzer(HealthReliabilityAnalysisService analysisService) {
        this.analysisService = analysisService;
    }

    @Override
    public String module() {
        return CATEGORY;
    }

    @Override
    public Evaluation evaluate(ProjectContext context) {
        return analysisService.evaluate(context);
    }
}
