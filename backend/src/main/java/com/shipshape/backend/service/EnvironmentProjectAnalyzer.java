package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Component("ENVIRONMENT")
public class EnvironmentProjectAnalyzer implements ProjectAnalyzer {
    private static final Set<String> INCOMPLETE_RULES = Set.of(
            "ENVIRONMENT.ERROR", "ENVIRONMENT.LIMIT", "ENVIRONMENT.PARSE_ERROR", "ENVIRONMENT.NOT_CHECKED"
    );

    private final EnvironmentConfigurationService configurationService;

    public EnvironmentProjectAnalyzer(EnvironmentConfigurationService configurationService) {
        this.configurationService = configurationService;
    }

    @Override
    public String module() {
        return "ENVIRONMENT";
    }

    @Override
    public List<Finding> analyze(ProjectContext context) {
        return configurationService.analyze(context).findings();
    }

    @Override
    public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
        List<Finding> safeFindings = findings == null ? List.of() : findings;
        List<ProjectAnalyzerFileResult> results = new ArrayList<>();
        for (ProjectFile file : context.files()) {
            if (!file.textContent()) {
                results.add(new ProjectAnalyzerFileResult(file.path(), FileAnalysisStatus.UNSUPPORTED));
                continue;
            }
            if (!configurationService.supports(file.path(), file.type())) {
                results.add(new ProjectAnalyzerFileResult(file.path(), FileAnalysisStatus.NOT_ANALYZED));
                continue;
            }
            boolean incomplete = safeFindings.stream()
                    .anyMatch(finding -> file.path().equals(finding.getFilePath())
                            && INCOMPLETE_RULES.contains(finding.getRuleId()));
            results.add(new ProjectAnalyzerFileResult(
                    file.path(),
                    incomplete ? FileAnalysisStatus.PARSE_ERROR : FileAnalysisStatus.ANALYZED
            ));
        }
        return results;
    }
}
