package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnvironmentProjectAnalyzerTest {
    private final EnvironmentProjectAnalyzer analyzer =
            new EnvironmentProjectAnalyzer(new EnvironmentConfigurationService());

    @Test
    void reportsEnvironmentModule() {
        assertEquals("ENVIRONMENT", analyzer.module());
    }

    @Test
    void reportsNoSupportedFilesAsNotChecked() {
        ProjectContext context = context("notes.txt", ProjectFileType.OTHER, "nothing relevant");

        List<Finding> findings = analyzer.analyze(context);

        assertTrue(findings.stream().anyMatch(finding ->
                "ENVIRONMENT.NOT_CHECKED".equals(finding.getRuleId())));
        assertEquals(FileAnalysisStatus.NOT_ANALYZED, analyzedStatus(context, findings, "notes.txt"));
    }

    @Test
    void supportedFilesAreMarkedAnalyzed() {
        ProjectContext context = context(".env", ProjectFileType.CONFIG, "APP_NAME=shipshape\n");

        List<Finding> findings = analyzer.analyze(context);

        assertEquals(FileAnalysisStatus.ANALYZED, analyzedStatus(context, findings, ".env"));
    }

    @Test
    void unsafeComposeYamlIsMarkedParseError() {
        ProjectContext context = context("docker-compose.yml", ProjectFileType.COMPOSE,
                "services: !unsupported-data-tag [sample]\n");

        List<Finding> findings = analyzer.analyze(context);

        assertTrue(findings.stream().anyMatch(finding ->
                "ENVIRONMENT.PARSE_ERROR".equals(finding.getRuleId())));
        assertEquals(FileAnalysisStatus.PARSE_ERROR,
                analyzedStatus(context, findings, "docker-compose.yml"));
    }

    @Test
    void oversizedDotenvIsMarkedParseError() {
        ProjectContext context = context(".env", ProjectFileType.CONFIG, "KEY=" + "a".repeat(2_100) + "\n");

        List<Finding> findings = analyzer.analyze(context);

        assertTrue(findings.stream().anyMatch(finding ->
                "ENVIRONMENT.LIMIT".equals(finding.getRuleId())));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, analyzedStatus(context, findings, ".env"));
    }

    @Test
    void binaryFilesAreMarkedUnsupported() {
        ProjectFile binary = new ProjectFile("blob.bin", ProjectFileType.UNSUPPORTED, 1, false, "");
        ProjectContext context = new ProjectContext("TEST", "test", List.of(binary));

        List<Finding> findings = analyzer.analyze(context);

        assertEquals(FileAnalysisStatus.UNSUPPORTED,
                analyzer.analyzedFiles(context, findings).get(0).status());
    }

    private static ProjectContext context(String path, ProjectFileType type, String content) {
        ProjectFile file = new ProjectFile(
                path, type, content.getBytes(StandardCharsets.UTF_8).length, true, content
        );
        return new ProjectContext("TEST", "test", List.of(file));
    }

    private FileAnalysisStatus analyzedStatus(ProjectContext context,
                                              List<Finding> findings,
                                              String path) {
        return analyzer.analyzedFiles(context, findings).stream()
                .filter(result -> path.equals(result.path()))
                .findFirst()
                .orElseThrow()
                .status();
    }
}
