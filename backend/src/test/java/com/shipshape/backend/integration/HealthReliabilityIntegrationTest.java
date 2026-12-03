package com.shipshape.backend.integration;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalysisResponse;
import com.shipshape.backend.dto.ProjectFileSummary;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class HealthReliabilityIntegrationTest {
    private static final Set<String> RULES = Set.of(
            "HEALTH-001", "HEALTH-002", "HEALTH-003", "HEALTH-004",
            "RELIABILITY-001", "RELIABILITY-002", "RELIABILITY-003"
    );

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void riskyFixtureReportsHealthAndReliabilityWarningsWithExistingPipelineResults() throws Exception {
        Result result = fixture("risky", List.of("application-prod.yml", "compose.yml", "Dockerfile"));

        assertEquals("WARNING", module(result, "HEALTH_RELIABILITY"));
        assertTrue(result.report().implementedModules().contains("HEALTH_RELIABILITY"));
        assertEquals(RULES, health(result).stream().map(Finding::getRuleId).collect(Collectors.toSet()));
        assertTrue(has(result, "HEALTH-002", "WARNING", "application-prod.yml"));
        assertTrue(has(result, "HEALTH-004", "WARNING", "application-prod.yml"));
        assertTrue(hasService(result, "RELIABILITY-001", "WARNING", "api", "compose.yml"));
        assertTrue(hasService(result, "RELIABILITY-002", "WARNING", "db", "compose.yml"));
        assertTrue(has(result, "RELIABILITY-001", "WARNING", "Dockerfile"));
        assertTrue(health(result).stream().allMatch(finding -> finding.getLineNumber() != null),
                health(result).stream().filter(finding -> finding.getLineNumber() == null)
                        .map(finding -> finding.getRuleId() + ":" + finding.getServiceIdentifier() + ":" + finding.getFilePath())
                        .collect(Collectors.joining(",")));
        assertTrue(health(result).stream().allMatch(finding -> "HEALTH_RELIABILITY".equals(finding.getCategory())));
        assertFalse(result.report().coverageComplete());
        assertSafe(result);
    }

    @Test
    void correctedFixturePassesAllHealthRulesAndMarksRelevantFilesAnalyzed() throws Exception {
        Result result = fixture("corrected",
                List.of("application-prod.properties", "compose.yml", "Dockerfile"));

        assertEquals("PASS", module(result, "HEALTH_RELIABILITY"));
        assertEquals(RULES, health(result).stream().map(Finding::getRuleId).collect(Collectors.toSet()));
        assertTrue(health(result).stream().allMatch(finding -> "PASS".equals(finding.getStatus())));
        assertFalse(result.report().incompleteModules().contains("HEALTH_RELIABILITY"));
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, "application-prod.properties").analysisStatus());
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, "compose.yml").analysisStatus());
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, "Dockerfile").analysisStatus());
        assertSafe(result);
    }

    @Test
    void regressionFixtureStaysNotCheckedAndExposesParseErrorsWithoutLeakingValues() throws Exception {
        Result result = fixture("regression", List.of(
                "dev/application-dev.properties",
                "imported/application-prod.yaml",
                "container/compose.yml",
                "container/Dockerfile"
        ));

        assertEquals("NOT_CHECKED", module(result, "HEALTH_RELIABILITY"));
        assertTrue(has(result, "HEALTH-001", "NOT_CHECKED", "dev/application-dev.properties"));
        assertTrue(has(result, "HEALTH-001", "NOT_CHECKED", "imported/application-prod.yaml"));
        assertTrue(has(result, "HEALTH_RELIABILITY.PARSE_ERROR", "NOT_CHECKED", "container/compose.yml"));
        assertTrue(health(result).stream().noneMatch(finding -> Set.of("PASS", "WARNING", "FAIL", "ERROR")
                .contains(finding.getStatus())));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "container/compose.yml").analysisStatus());
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, "container/Dockerfile").analysisStatus());
        assertSafe(result);
    }

    private Result fixture(String name, List<String> paths) throws Exception {
        List<MockMultipartFile> files = new ArrayList<>();
        for (String path : paths) {
            files.add(new MockMultipartFile("files", path, "text/plain",
                    Files.readAllBytes(Path.of("src/test/resources/health-reliability", name, path))));
        }
        return analyze(name, files);
    }

    @Test
    void interpolatedDependencyIsRedactedAcrossTheResponse() throws Exception {
        var upload = text("compose.yml", "services:\n  app:\n    depends_on: [\"${TARGET:-SyntheticHealthFallback}\"]\n");
        var result = analyze("dependency-redaction", List.of(upload));
        assertFalse(result.body().contains("SyntheticHealthFallback"));
        assertTrue(hasService(result, "RELIABILITY-002", "NOT_CHECKED", "unknown", "compose.yml"));
        assertTrue(result.report().incompleteModules().contains("HEALTH_RELIABILITY"));
    }

    @Test
    void dependencyMappingKeyAndDeclarationAreRedactedInTheWholeResponse() throws Exception {
        var upload = text("compose.yml", """
                services:
                  app:
                    depends_on:
                      "${TARGET:-SyntheticHealthKey}": {condition: service_healthy}
                  "${TARGET:-SyntheticHealthKey}": {image: 'example/app:1'}
                """);
        var result = analyze("dependency-mapping-redaction", List.of(upload));
        assertTrue(hasService(result, "RELIABILITY-002", "NOT_CHECKED", "unknown", "compose.yml"));
        assertSafe(result);
    }

    @Test
    void scopedDockerfileLimitDoesNotOverrideValidCoreInventory() throws Exception {
        String healthcheck = "FROM alpine:3.20\nHEALTHCHECK --interval=30s --timeout=5s CMD ";
        var result = analyze("inventory", List.of(
                text("long/Dockerfile", "# filler\n".repeat(460) + healthcheck + "probe"),
                text("limited/Dockerfile", healthcheck + "x ".repeat(130) + "probe"),
                text("blank/Dockerfile", " \t\n")
        ));
        assertTrue(has(result, "RELIABILITY-001", "PASS", "long/Dockerfile"));
        assertTrue(has(result, "HEALTH_RELIABILITY.LIMIT", "NOT_CHECKED", "limited/Dockerfile"));
        assertTrue(result.report().incompleteModules().contains("HEALTH_RELIABILITY"));
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, "long/Dockerfile").analysisStatus());
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, "limited/Dockerfile").analysisStatus());
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "blank/Dockerfile").analysisStatus());
    }

    private Result analyze(String name, List<MockMultipartFile> files) throws Exception {
        var request = multipart("/api/projects/analyze/files");
        files.forEach(request::file);
        String body = mvc.perform(request.param("projectName", "health-" + name)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new Result(body, mapper.readValue(body, ProjectAnalysisResponse.class));
    }

    private static MockMultipartFile text(String path, String content) {
        return new MockMultipartFile("files", path, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    private static List<Finding> health(Result result) {
        return result.report().findings().stream()
                .filter(finding -> "HEALTH_RELIABILITY".equals(finding.getCategory()))
                .toList();
    }

    private static boolean has(Result result, String rule, String status, String path) {
        return health(result).stream().anyMatch(finding -> rule.equals(finding.getRuleId())
                && status.equals(finding.getStatus()) && Objects.equals(path, finding.getFilePath()));
    }

    private static boolean hasService(Result result, String rule, String status, String service, String path) {
        return health(result).stream().anyMatch(finding -> rule.equals(finding.getRuleId())
                && status.equals(finding.getStatus()) && service.equals(finding.getServiceIdentifier())
                && Objects.equals(path, finding.getFilePath()));
    }

    private static ProjectFileSummary inventory(Result result, String path) {
        return result.report().inventory().stream()
                .filter(file -> path.equals(file.path()))
                .findFirst()
                .orElseThrow();
    }

    private static String module(Result result, String name) {
        return result.report().modules().stream()
                .filter(item -> name.equals(item.module()))
                .findFirst()
                .orElseThrow()
                .status();
    }

    private static void assertSafe(Result result) {
        for (Finding finding : health(result)) {
            String combined = String.join(" ", List.of(
                    String.valueOf(finding.getRuleId()), String.valueOf(finding.getName()),
                    String.valueOf(finding.getExplanation()), String.valueOf(finding.getSuggestedAction()),
                    String.valueOf(finding.getRecommendation()), String.valueOf(finding.getFilePath()),
                    String.valueOf(finding.getMaskedEvidence())
            ));
            assertFalse(combined.contains("SyntheticHealth"));
        }
        assertFalse(result.body().contains("SyntheticHealth"));
    }

    private record Result(String body, ProjectAnalysisResponse report) {
    }
}
