package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Component("DEPENDENCIES")
public class DependencyProjectAnalyzer implements ProjectAnalyzer {
    private static final String MODULE = "DEPENDENCIES";
    private static final Set<String> INCOMPLETE_RULES = Set.of(
            "DEPENDENCIES.LIMIT", "DEPENDENCIES.PARSE_ERROR", "DEPENDENCIES.NOT_CHECKED"
    );

    private final DependencyAnalysisService analysisService;

    public DependencyProjectAnalyzer(DependencyAnalysisService analysisService) {
        this.analysisService = analysisService;
    }

    @Override
    public String module() {
        return MODULE;
    }

    @Override
    public List<Finding> analyze(ProjectContext context) {
        return analysisService.analyze(context);
    }

    @Override
    public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
        List<Finding> safeFindings = findings == null ? List.of() : findings;
        List<ProjectAnalyzerFileResult> results = new ArrayList<>();
        for (ProjectFile file : context.files()) {
            if (DependencyManifestParser.format(file.path()) == null) {
                results.add(new ProjectAnalyzerFileResult(file.path(), FileAnalysisStatus.NOT_ANALYZED));
                continue;
            }
            if (!file.textContent()) {
                results.add(new ProjectAnalyzerFileResult(file.path(), FileAnalysisStatus.UNSUPPORTED));
                continue;
            }
            boolean incomplete = safeFindings.stream().anyMatch(finding -> file.path().equals(finding.getFilePath())
                    && INCOMPLETE_RULES.contains(finding.getRuleId()));
            results.add(new ProjectAnalyzerFileResult(
                    file.path(),
                    incomplete ? FileAnalysisStatus.PARSE_ERROR : FileAnalysisStatus.ANALYZED
            ));
        }
        return results;
    }
}
