package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Component("IGNORE")
public class IgnoreProjectAnalyzer implements ProjectAnalyzer {
    private final IgnoreFileAnalysisService ignoreFiles;

    public IgnoreProjectAnalyzer(IgnoreFileAnalysisService ignoreFiles) {
        this.ignoreFiles = ignoreFiles;
    }

    @Override
    public String module() {
        return "IGNORE";
    }

    @Override
    public List<Finding> analyze(ProjectContext context) {
        return ignoreFiles.analyze(context);
    }

    @Override
    public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
        Set<String> unreadablePolicies = new HashSet<>();
        if (findings != null) {
            for (Finding finding : findings) {
                if ("IGNORE.PARSE_ERROR".equals(finding.getRuleId()) || "IGNORE.LIMIT".equals(finding.getRuleId())) {
                    unreadablePolicies.add(finding.getFilePath());
                }
            }
        }
        return context.files().stream().map(file -> {
            FileAnalysisStatus status;
            if (!file.textContent()) {
                status = FileAnalysisStatus.UNSUPPORTED;
            } else if (!IgnoreFileAnalysisService.isIgnorePath(file.path())) {
                status = FileAnalysisStatus.NOT_ANALYZED;
            } else {
                status = unreadablePolicies.contains(file.path()) ? FileAnalysisStatus.PARSE_ERROR : FileAnalysisStatus.ANALYZED;
            }
            return new ProjectAnalyzerFileResult(file.path(), status);
        }).toList();
    }
}
