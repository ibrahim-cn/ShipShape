package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretProjectAnalyzerTest {
    private final SecretProjectAnalyzer analyzer = new SecretProjectAnalyzer(new SecretDetectionService());

    @Test
    void reportsReferencesAsNotCheckedInsteadOfPass() {
        ProjectContext context = context("application.properties", ProjectFileType.CONFIG,
                "db.password=${DB_PASSWORD}\ngithub.token=${{ secrets.GITHUB_TOKEN }}\n");

        List<Finding> findings = analyzer.analyze(context);

        assertTrue(findings.stream().anyMatch(finding ->
                "SECRET.REFERENCE_NOT_RESOLVED".equals(finding.getRuleId())
                        && "NOT_CHECKED".equals(finding.getStatus())));
        assertFalse(findings.stream().anyMatch(finding ->
                "SECRET.SCAN".equals(finding.getRuleId())));
        assertEquals(FileAnalysisStatus.ANALYZED, analyzer.analyzedFiles(context, findings).get(0).status());
    }

    @Test
    void reportsPassForCleanSupportedFiles() {
        ProjectContext context = context("config.json", ProjectFileType.CONFIG,
                "{\"mode\":\"readonly\"}\n");

        List<Finding> findings = analyzer.analyze(context);

        assertTrue(findings.stream().anyMatch(finding ->
                "SECRET.SCAN".equals(finding.getRuleId()) && "PASS".equals(finding.getStatus())));
    }

    @Test
    void reportsNoSupportedFilesAsNotChecked() {
        ProjectContext context = context("notes.txt", ProjectFileType.OTHER, "No configuration here.");

        List<Finding> findings = analyzer.analyze(context);
        List<ProjectAnalyzerFileResult> fileResults = analyzer.analyzedFiles(context, findings);

        assertTrue(findings.stream().anyMatch(finding ->
                "SECRET.NOT_CHECKED".equals(finding.getRuleId())));
        assertEquals(FileAnalysisStatus.UNSUPPORTED, fileResults.get(0).status());
    }

    @Test
    void reportsFindingLimitInsteadOfClaimingCompleteCoverage() {
        StringBuilder content = new StringBuilder();
        for (int index = 0; index < 45; index++) {
            content.append("PASSWORD=SyntheticLimitPassword!").append(index).append("\n");
        }
        ProjectContext context = context("application.properties", ProjectFileType.CONFIG, content.toString());

        List<Finding> findings = analyzer.analyze(context);

        assertEquals(40, findings.stream()
                .filter(finding -> "SECRET-001".equals(finding.getRuleId()))
                .count());
        assertTrue(findings.stream().anyMatch(finding ->
                "SECRET.LIMIT".equals(finding.getRuleId())
                        && "NOT_CHECKED".equals(finding.getStatus())));
        assertFalse(findings.stream().anyMatch(finding ->
                "SECRET.SCAN".equals(finding.getRuleId())));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, analyzer.analyzedFiles(context, findings).get(0).status());
    }

    private ProjectContext context(String path, ProjectFileType type, String content) {
        return new ProjectContext(
                "TEST",
                "secret-test",
                List.of(new ProjectFile(
                        path,
                        type,
                        content.getBytes(StandardCharsets.UTF_8).length,
                        true,
                        content
                ))
        );
    }
}
