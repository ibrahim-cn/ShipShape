package com.shipshape.backend.integration;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalysisResponse;
import com.shipshape.backend.dto.ProjectFileSummary;
import com.shipshape.backend.dto.ProjectFileType;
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
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SpringConfigAnalysisIntegrationTest {
    private static final String BASE_FILE = "src/main/resources/application.properties";
    private static final String PRODUCTION_FILE = "src/main/resources/application-prod.yml";
    private static final List<String> PROJECT_FILES = List.of("Dockerfile", "compose.yml", ".gitignore", ".dockerignore",
            ".env", ".env.example", BASE_FILE, PRODUCTION_FILE, "src/main/resources/application-dev.yaml");
    private static final List<String> REGRESSION_FILES = List.of("conflict/application.properties", "conflict/application.yml",
            "unresolved/application-production.properties", "imported/application-prod.yaml", "malformed/application-prod.yaml");
    private static final Set<String> RULES = Set.of("SPRING-001", "SPRING-002", "SPRING-003", "SPRING-004",
            "SPRING-005", "SPRING-006", "SPRING-007");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void riskyProductionFixtureReportsAllSevenRulesAndKeepsExistingAnalyzerResults() throws Exception {
        Result result = fixture("risky", PROJECT_FILES);
        assertEquals(Set.of("DOCKERFILE", "COMPOSE", "SECRETS", "ENVIRONMENT", "IGNORE", "SPRING_CONFIG", "DEPENDENCIES",
                        "HEALTH_RELIABILITY", "CI_CD", "VULNERABILITIES"),
                Set.copyOf(result.report().implementedModules()));
        assertEquals("FAIL", module(result, "SPRING_CONFIG"));
        assertEquals("FAIL", module(result, "SECRETS"));
        assertEquals(RULES, spring(result).stream().map(Finding::getRuleId).collect(Collectors.toSet()));
        assertTrue(has(result, "SPRING-006", "FAIL", PRODUCTION_FILE));
        for (String rule : List.of("SPRING-002", "SPRING-003", "SPRING-004", "SPRING-005", "SPRING-007")) {
            assertTrue(has(result, rule, "WARNING", PRODUCTION_FILE), rule);
        }
        assertTrue(spring(result).stream().filter(finding -> "FAIL".equals(finding.getStatus()) || "WARNING".equals(finding.getStatus()))
                .allMatch(finding -> finding.getLineNumber() != null && finding.getLineNumber() > 0));
        assertExistingPipeline(result);
        assertRedacted(result);
    }

    @Test
    void correctedProductionOverlayAndLaterDocumentsResolveAllSevenRules() throws Exception {
        Result result = fixture("corrected", PROJECT_FILES);
        assertEquals("PASS", module(result, "SPRING_CONFIG"));
        assertEquals("NOT_CHECKED", module(result, "SECRETS"));
        assertEquals(RULES, spring(result).stream().map(Finding::getRuleId).collect(Collectors.toSet()));
        assertTrue(spring(result).stream().allMatch(finding -> "PASS".equals(finding.getStatus())));
        assertTrue(has(result, "SPRING-006", "PASS", PRODUCTION_FILE));
        assertFalse(result.report().incompleteModules().contains("SPRING_CONFIG"));
        assertFalse(result.report().coverageComplete());
        assertEquals(ProjectFileType.CONFIG, inventory(result, BASE_FILE).type());
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, PRODUCTION_FILE).analysisStatus());
        assertExistingPipeline(result);
        assertRedacted(result);
    }

    @Test
    void regressionScopesReportConflictImportMalformedAndUnresolvedValuesWithoutDisclosure() throws Exception {
        Result result = fixture("regression", REGRESSION_FILES);
        assertEquals("NOT_CHECKED", module(result, "SPRING_CONFIG"));
        assertTrue(result.report().incompleteModules().contains("SPRING_CONFIG"));
        assertTrue(has(result, "SPRING-005", "NOT_CHECKED", "conflict/application.yml"));
        assertTrue(has(result, "SPRING-003", "NOT_CHECKED", "unresolved/application-production.properties"));
        assertTrue(has(result, "SPRING-002", "NOT_CHECKED", "unresolved/application-production.properties"));
        assertTrue(has(result, "SPRING-001", "NOT_CHECKED", "imported/application-prod.yaml"));
        assertTrue(has(result, "SPRING_CONFIG.PARSE_ERROR", "NOT_CHECKED", "malformed/application-prod.yaml"));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "malformed/application-prod.yaml").analysisStatus());
        assertTrue(spring(result).stream().noneMatch(finding -> Set.of("WARNING", "FAIL", "ERROR").contains(finding.getStatus())));
        assertRedacted(result);
    }

    @Test
    void inputAndResourceLimitsAreVisibleInCoverageAndInventory() throws Exception {
        Result result = request(List.of(text("limited/application-prod.yaml", "debug: " + "x".repeat(2_001)),
                new MockMultipartFile("files", "binary/application-production.properties", "application/octet-stream",
                        new byte[]{0, 1, 2})), "spring-input-limits");
        assertEquals("NOT_CHECKED", module(result, "SPRING_CONFIG"));
        assertTrue(has(result, "SPRING_CONFIG.LIMIT", "NOT_CHECKED", "limited/application-prod.yaml"));
        assertTrue(has(result, "SPRING_CONFIG.NOT_CHECKED", "NOT_CHECKED", "binary/application-production.properties"));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "limited/application-prod.yaml").analysisStatus());
        assertEquals(FileAnalysisStatus.UNSUPPORTED, inventory(result, "binary/application-production.properties").analysisStatus());
        assertTrue(spring(result).stream().noneMatch(finding -> "PASS".equals(finding.getStatus())));
    }

    @Test
    void missingProductionEvidenceDoesNotBecomeACleanScan() throws Exception {
        Result result = request(List.of(text("src/test/resources/application-prod.yml", "debug: false\n"),
                text("application-dev.properties", "debug=true\n")), "spring-no-production");
        assertEquals("NOT_CHECKED", module(result, "SPRING_CONFIG"));
        assertTrue(result.report().notCheckedModules().contains("SPRING_CONFIG"));
        assertTrue(has(result, "SPRING-001", "NOT_CHECKED", "application-dev.properties"));
        assertTrue(spring(result).stream().noneMatch(finding -> "PASS".equals(finding.getStatus())));
    }

    @Test
    void unsupportedYamlTagCannotProduceASafeResultOrExposeTheInput() throws Exception {
        Result result = request(List.of(text("application-prod.yaml", "debug: !test-marker SyntheticSpringTask07TagNeverEcho\n")),
                "spring-yaml-tag");
        assertEquals("NOT_CHECKED", module(result, "SPRING_CONFIG"));
        assertTrue(has(result, "SPRING_CONFIG.PARSE_ERROR", "NOT_CHECKED", "application-prod.yaml"));
        assertFalse(result.body().contains("SyntheticSpringTask07TagNeverEcho"));
        assertFalse(result.body().contains("!test-marker"));
    }

    private Result fixture(String name, List<String> paths) throws Exception {
        List<MockMultipartFile> files = new ArrayList<>();
        for (String path : paths) {
            String source = path.equals(".gitignore") ? ".gitignore.fixture" : path;
            files.add(new MockMultipartFile("files", path, "text/plain",
                    Files.readAllBytes(Path.of("src/test/resources/spring-config-analysis", name, source))));
        }
        return request(files, "spring-" + name);
    }

    private Result request(List<MockMultipartFile> files, String name) throws Exception {
        var request = multipart("/api/projects/analyze/files");
        files.forEach(request::file);
        String body = mvc.perform(request.param("projectName", name)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new Result(body, mapper.readValue(body, ProjectAnalysisResponse.class));
    }

    private static MockMultipartFile text(String path, String content) {
        return new MockMultipartFile("files", path, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertExistingPipeline(Result result) {
        for (String rule : List.of("DOCKER-001", "COMPOSE-001", "ENV-001", "IGNORE-002")) {
            assertTrue(result.report().findings().stream().anyMatch(finding -> rule.equals(finding.getRuleId())
                    && "PASS".equals(finding.getStatus())), rule);
        }
    }

    private static void assertRedacted(Result result) {
        assertFalse(result.body().contains("SyntheticSpringTask07"));
        assertFalse(result.body().contains("config.example.invalid"));
        assertTrue(spring(result).stream().allMatch(finding -> finding.getMaskedEvidence() == null
                || "spring-setting (value withheld)".equals(finding.getMaskedEvidence())));
    }

    private static List<Finding> spring(Result result) {
        return result.report().findings().stream().filter(finding -> "SPRING_CONFIG".equals(finding.getCategory())).toList();
    }

    private static boolean has(Result result, String rule, String status, String path) {
        return spring(result).stream().anyMatch(finding -> rule.equals(finding.getRuleId()) && status.equals(finding.getStatus())
                && path.equals(finding.getFilePath()));
    }

    private static ProjectFileSummary inventory(Result result, String path) {
        return result.report().inventory().stream().filter(file -> path.equals(file.path())).findFirst().orElseThrow();
    }

    private static String module(Result result, String name) {
        return result.report().modules().stream().filter(item -> name.equals(item.module())).findFirst().orElseThrow().status();
    }

    private record Result(String body, ProjectAnalysisResponse report) { }
}
