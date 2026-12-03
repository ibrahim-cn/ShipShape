package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Component("SPRING_CONFIG")
public class SpringConfigProjectAnalyzer implements ProjectAnalyzer {
    private final SpringConfigurationAnalysisService configuration;

    public SpringConfigProjectAnalyzer(SpringConfigurationAnalysisService configuration) {
        this.configuration = configuration;
    }

    @Override
    public String module() {
        return "SPRING_CONFIG";
    }

    @Override
    public List<Finding> analyze(ProjectContext context) {
        return configuration.analyze(context);
    }

    @Override
    public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
        Set<String> rejected = new HashSet<>();
        for (Finding finding : findings) {
            if ("SPRING_CONFIG.PARSE_ERROR".equals(finding.getRuleId()) || "SPRING_CONFIG.LIMIT".equals(finding.getRuleId())) {
                rejected.add(finding.getFilePath());
            }
        }
        return context.files().stream().filter(SpringConfigParser::supports).map(file ->
                new ProjectAnalyzerFileResult(file.path(), !file.textContent() ? FileAnalysisStatus.UNSUPPORTED
                        : rejected.contains(file.path()) ? FileAnalysisStatus.PARSE_ERROR : FileAnalysisStatus.ANALYZED)).toList();
    }
}
