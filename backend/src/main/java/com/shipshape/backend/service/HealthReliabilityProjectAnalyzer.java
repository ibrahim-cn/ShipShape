package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Component("HEALTH_RELIABILITY")
public class HealthReliabilityProjectAnalyzer implements ProjectAnalyzer {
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
    public List<Finding> analyze(ProjectContext context) {
        return analysisService.analyze(context);
    }

    @Override
    public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
        Set<String> rejected = new HashSet<>();
        for (Finding finding : findings) {
            if ("HEALTH_RELIABILITY.PARSE_ERROR".equals(finding.getRuleId())) {
                rejected.add(finding.getFilePath());
            }
        }
        return context.files().stream()
                .filter(file -> relevant(file))
                .map(file -> new ProjectAnalyzerFileResult(
                        file.path(),
                        !file.textContent() ? FileAnalysisStatus.UNSUPPORTED
                                : rejected.contains(file.path()) ? FileAnalysisStatus.PARSE_ERROR
                                : FileAnalysisStatus.ANALYZED
                ))
                .toList();
    }

    private boolean relevant(ProjectFile file) {
        return SpringConfigParser.supports(file)
                || file.type() == ProjectFileType.COMPOSE
                || file.type() == ProjectFileType.DOCKERFILE;
    }
}
