package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Component("SECRETS")
public class SecretProjectAnalyzer implements ProjectAnalyzer {
    private static final Set<String> INCOMPLETE_RULES = Set.of("SECRET.ERROR", "SECRET.LIMIT");

    private static final List<String> LIMITATIONS = List.of(
            "Raw credential values are never returned.",
            "Static pattern detection does not prove that a credential is valid or active.",
            "References to external secret stores are not resolved.",
            "A successful scan does not imply that the project is production-ready."
    );

    private final SecretDetectionService detectionService;

    public SecretProjectAnalyzer(SecretDetectionService detectionService) {
        this.detectionService = detectionService;
    }

    @Override
    public String module() {
        return "SECRETS";
    }

    @Override
    public List<Finding> analyze(ProjectContext context) {
        List<Finding> findings = new ArrayList<>();
        int supportedFiles = 0;
        boolean referencesSeen = false;

        for (ProjectFile file : context.files()) {
            if (!file.textContent() || !detectionService.supports(file.path(), file.type())) {
                continue;
            }
            supportedFiles++;
            try {
                SecretDetectionService.ScanResult result = detectionService.scan(
                        file.path(), file.type(), file.content()
                );
                findings.addAll(result.findings());
                referencesSeen = referencesSeen || result.referencesSeen();
                if (result.truncated() || result.findingLimitReached()) {
                    findings.add(limitFinding(file.path()));
                }
            } catch (RuntimeException ex) {
                findings.add(errorFinding(file.path()));
            }
        }

        if (supportedFiles == 0) {
            findings.add(noSupportedFilesFinding());
        } else if (referencesSeen) {
            findings.add(referenceFinding());
        } else if (findings.isEmpty()) {
            findings.add(passFinding());
        }
        return findings;
    }

    @Override
    public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
        List<Finding> safeFindings = findings == null ? List.of() : findings;
        List<ProjectAnalyzerFileResult> results = new ArrayList<>();
        for (ProjectFile file : context.files()) {
            if (!file.textContent() || !detectionService.supports(file.path(), file.type())) {
                results.add(new ProjectAnalyzerFileResult(file.path(), FileAnalysisStatus.UNSUPPORTED));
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

    private Finding noSupportedFilesFinding() {
        return summaryFinding(
                "SECRET.NOT_CHECKED",
                "Secret Detection Input",
                FindingStatus.NOT_CHECKED,
                FindingSeverity.LOW,
                "No supported text configuration or source file was available for secret detection.",
                "Upload a supported .env, configuration, Dockerfile, Compose, workflow, or source file."
        );
    }

    private Finding referenceFinding() {
        return summaryFinding(
                "SECRET.REFERENCE_NOT_RESOLVED",
                "Unresolved Secret References",
                FindingStatus.NOT_CHECKED,
                FindingSeverity.LOW,
                "Sensitive values are supplied through references that this static scan cannot resolve.",
                "Verify that the deployment secret store supplies each referenced value before relying on this scan."
        );
    }

    private Finding passFinding() {
        return summaryFinding(
                "SECRET.SCAN",
                "Static Secret Scan",
                FindingStatus.PASS,
                FindingSeverity.INFO,
                "No literal credential patterns were detected in the supported text files.",
                "No action required for the detectable static rules."
        );
    }

    private Finding limitFinding(String path) {
        Finding finding = summaryFinding(
                "SECRET.LIMIT",
                "Secret Scan Limit",
                FindingStatus.NOT_CHECKED,
                FindingSeverity.LOW,
                "The secret scanner reached a content or finding limit, so coverage is incomplete even though earlier findings were kept.",
                "Split very large files or lines and resubmit them for a complete static scan."
        );
        finding.setFilePath(path);
        return finding;
    }

    private Finding errorFinding(String path) {
        Finding finding = summaryFinding(
                "SECRET.ERROR",
                "Secret Analyzer",
                FindingStatus.ERROR,
                FindingSeverity.HIGH,
                "The secret analyzer could not complete this file.",
                "Retry with a smaller, text-based project."
        );
        finding.setFilePath(path);
        return finding;
    }

    private Finding summaryFinding(String ruleId, String name, String status, String severity,
                                   String explanation, String remediation) {
        return new Finding(
                ruleId,
                "SECRETS",
                name,
                status,
                severity,
                explanation,
                remediation,
                remediation,
                null,
                null,
                null,
                LIMITATIONS
        );
    }
}
