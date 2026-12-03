package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Component("DOCKERFILE")
public class DockerfileProjectAnalyzer implements ProjectAnalyzer {
    private static final String CATEGORY = "DOCKERFILE";
    private static final Set<String> INPUT_ERROR_RULES = Set.of(
            "DOCKERFILE.EMPTY", "DOCKERFILE.LIMIT", "DOCKERFILE.ERROR"
    );
    private static final List<String> LIMITATION = List.of(
            "Dockerfile files are analyzed as text and are never executed."
    );

    private final DockerfileAnalysisService dockerfileAnalysisService;

    public DockerfileProjectAnalyzer(DockerfileAnalysisService dockerfileAnalysisService) {
        this.dockerfileAnalysisService = dockerfileAnalysisService;
    }

    @Override
    public String module() {
        return CATEGORY;
    }

    @Override
    public List<Finding> analyze(ProjectContext context) {
        List<ProjectFile> dockerfiles = dockerfiles(context);
        if (dockerfiles.isEmpty()) {
            return List.of(new Finding(
                    "DOCKERFILE.NOT_CHECKED",
                    CATEGORY,
                    "Dockerfile Analysis",
                    FindingStatus.NOT_CHECKED,
                    FindingSeverity.LOW,
                    "No Dockerfile was found in the uploaded project files.",
                    "Upload a Dockerfile to run the Dockerfile rules.",
                    "Upload a Dockerfile to run the Dockerfile rules.",
                    null,
                    null,
                    null,
                    LIMITATION
            ));
        }

        List<Finding> findings = new ArrayList<>();
        for (ProjectFile file : dockerfiles) {
            String content = file.content();
            if (content == null || content.isBlank()) {
                findings.add(emptyFinding(file.path()));
                continue;
            }
            if (content.length() > DockerfileAnalysisService.MAX_CONTENT_LENGTH) {
                findings.add(limitFinding(file.path()));
                continue;
            }
            try {
                findings.addAll(dockerfileAnalysisService.analyze(
                        file.path(),
                        content,
                        hasDockerignoreUpload(context, file)
                ).getFindings());
            } catch (RuntimeException ex) {
                findings.add(errorFinding(file.path()));
            }
        }
        return findings;
    }

    @Override
    public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
        return dockerfiles(context).stream()
                .map(file -> new ProjectAnalyzerFileResult(
                        file.path(),
                        hasParseError(findings, file.path())
                                ? FileAnalysisStatus.PARSE_ERROR
                                : FileAnalysisStatus.ANALYZED
                ))
                .toList();
    }

    private List<ProjectFile> dockerfiles(ProjectContext context) {
        return context.files().stream()
                .filter(file -> file.type() == ProjectFileType.DOCKERFILE && file.textContent())
                .toList();
    }

    private boolean hasDockerignoreUpload(ProjectContext context, ProjectFile dockerfile) {
        int separator = dockerfile.path().lastIndexOf('/');
        String directory = separator >= 0 ? dockerfile.path().substring(0, separator + 1) : "";
        String expectedPath = directory + ".dockerignore";
        String specificPath = dockerfile.path() + ".dockerignore";
        return context.files().stream()
                .anyMatch(file -> (expectedPath.equals(file.path()) || specificPath.equals(file.path()))
                        && file.textContent()
                        && !file.content().isBlank());
    }

    private boolean hasParseError(List<Finding> findings, String filePath) {
        if (findings == null) {
            return false;
        }
        return findings.stream().anyMatch(finding ->
                INPUT_ERROR_RULES.contains(finding.getRuleId())
                        && filePath.equals(finding.getFilePath()));
    }

    private Finding emptyFinding(String filePath) {
        return new Finding(
                "DOCKERFILE.EMPTY",
                CATEGORY,
                "Dockerfile Analysis",
                FindingStatus.FAIL,
                FindingSeverity.HIGH,
                "The Dockerfile is empty or contains only whitespace, so no instructions could be analyzed.",
                "Provide a Dockerfile with at least a FROM instruction.",
                "Provide a Dockerfile with at least a FROM instruction.",
                filePath,
                null,
                null,
                LIMITATION
        );
    }

    private Finding limitFinding(String filePath) {
        return new Finding(
                "DOCKERFILE.LIMIT",
                CATEGORY,
                "Dockerfile Analysis",
                FindingStatus.NOT_CHECKED,
                FindingSeverity.LOW,
                "The Dockerfile exceeds the supported analysis length and was not analyzed.",
                "Reduce the Dockerfile to within the supported limit.",
                "Reduce the Dockerfile to within the supported limit.",
                filePath,
                null,
                null,
                LIMITATION
        );
    }

    private Finding errorFinding(String filePath) {
        return new Finding(
                "DOCKERFILE.ERROR",
                CATEGORY,
                "Dockerfile Analysis",
                FindingStatus.ERROR,
                FindingSeverity.HIGH,
                "The Dockerfile could not be analyzed safely.",
                "Provide a smaller, valid UTF-8 Dockerfile and retry.",
                "Provide a smaller, valid UTF-8 Dockerfile and retry.",
                filePath,
                null,
                null,
                LIMITATION
        );
    }
}
