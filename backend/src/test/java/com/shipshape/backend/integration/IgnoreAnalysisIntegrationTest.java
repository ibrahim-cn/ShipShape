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
class IgnoreAnalysisIntegrationTest {
    private static final List<String> PATHS = List.of(".gitignore", ".dockerignore", "Dockerfile.prod.dockerignore",
            "Dockerfile.prod", "compose.yml", ".env", ".env.example", "package.json", "src/.gitignore", "src/main.js");
    private static final Set<String> RULES = Set.of("IGNORE-001", "IGNORE-002", "IGNORE-003", "IGNORE-004", "IGNORE-005", "IGNORE-006");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void riskyFixtureReportsAllSixRulesAndPreservesExistingAnalyzers() throws Exception {
        Result result = fixture("risky");
        assertEquals(Set.of("SPRING_CONFIG", "IGNORE", "ENVIRONMENT", "SECRETS", "COMPOSE", "DOCKERFILE", "DEPENDENCIES",
                        "HEALTH_RELIABILITY", "CI_CD", "VULNERABILITIES"),
                Set.copyOf(result.response().implementedModules()));
        assertEquals("NOT_CHECKED", moduleStatus(result, "SPRING_CONFIG"));
        assertEquals("FAIL", moduleStatus(result, "IGNORE"));
        assertEquals("FAIL", moduleStatus(result, "SECRETS"));
        assertTrue(result.response().findings().stream().anyMatch(finding -> "DOCKER-001".equals(finding.getRuleId())
                && "PASS".equals(finding.getStatus()) && "Dockerfile.prod".equals(finding.getFilePath())));
        assertTrue(result.response().findings().stream().anyMatch(finding -> "COMPOSE-001".equals(finding.getRuleId())
                && "PASS".equals(finding.getStatus())));
        assertTrue(result.response().findings().stream().anyMatch(finding -> "ENV-001".equals(finding.getRuleId())));
        assertTrue(ignore(result).stream().map(Finding::getRuleId).collect(Collectors.toSet()).containsAll(RULES));
        assertTrue(has(result, "IGNORE-003", "FAIL", "Dockerfile.prod.dockerignore"));
        assertTrue(has(result, "IGNORE-004", "WARNING", "Dockerfile.prod.dockerignore"));
        assertTrue(has(result, "IGNORE-005", "WARNING", "Dockerfile.prod.dockerignore"));
        assertTrue(has(result, "IGNORE-006", "WARNING", "src/.gitignore"));
        assertTrue(has(result, "IGNORE-006", "WARNING", "Dockerfile.prod.dockerignore"));
        assertFalse(result.response().coverageComplete());
        assertNoFixtureValues(result);
    }

    @Test
    void correctedFixtureUsesTheSpecificDockerPolicyAndDoesNotClaimCompleteCoverage() throws Exception {
        Result result = fixture("corrected");
        assertEquals("NOT_CHECKED", moduleStatus(result, "IGNORE"));
        assertEquals("NOT_CHECKED", moduleStatus(result, "SECRETS"));
        assertTrue(has(result, "IGNORE-002", "PASS", "Dockerfile.prod.dockerignore"));
        assertFalse(has(result, "IGNORE-002", "PASS", ".dockerignore"));
        assertTrue(ignore(result).stream().filter(finding -> "PASS".equals(finding.getStatus()))
                .map(Finding::getRuleId).collect(Collectors.toSet()).containsAll(RULES));
        assertTrue(ignore(result).stream().noneMatch(finding -> Set.of("WARNING", "FAIL", "ERROR").contains(finding.getStatus())));
        assertTrue(has(result, "IGNORE-004", "NOT_CHECKED", "src/.gitignore"));
        assertTrue(result.response().incompleteModules().contains("IGNORE"));
        assertFalse(result.response().coverageComplete());
        for (String path : List.of(".gitignore", "src/.gitignore", ".dockerignore", "Dockerfile.prod.dockerignore")) {
            ProjectFileSummary uploaded = summary(result, path);
            assertEquals(ProjectFileType.IGNORE_CONFIG, uploaded.type());
            assertEquals(FileAnalysisStatus.ANALYZED, uploaded.analysisStatus());
        }
        assertEquals(ProjectFileType.DOCKERFILE, summary(result, "Dockerfile.prod").type());
        assertNoFixtureValues(result);
    }

    @Test
    void unreadableAndMalformedPoliciesRemainIncompleteAndDoNotLeakTheInput() throws Exception {
        Result result = request(List.of(text(".gitignore", "[SyntheticMalformedIgnoreNeverEcho\n"),
                new MockMultipartFile("files", ".dockerignore", "application/octet-stream", new byte[]{0, 1, 2})), "ignore-malformed");

        assertEquals("NOT_CHECKED", moduleStatus(result, "IGNORE"));
        assertTrue(has(result, "IGNORE.PARSE_ERROR", "NOT_CHECKED", ".gitignore"));
        assertTrue(has(result, "IGNORE.NOT_CHECKED", "NOT_CHECKED", ".dockerignore"));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, summary(result, ".gitignore").analysisStatus());
        assertEquals(FileAnalysisStatus.UNSUPPORTED, summary(result, ".dockerignore").analysisStatus());
        assertFalse(result.body().contains("SyntheticMalformedIgnoreNeverEcho"));
    }

    @Test
    void overlongPolicyReportsItsLimitInsteadOfMatchingOnlyThePrefix() throws Exception {
        Result result = request(List.of(text(".gitignore", ".env\n" + "x".repeat(513) + "\n")), "ignore-limit");
        assertEquals("NOT_CHECKED", moduleStatus(result, "IGNORE"));
        assertTrue(has(result, "IGNORE.LIMIT", "NOT_CHECKED", ".gitignore"));
        assertTrue(ignore(result).stream().noneMatch(finding -> "PASS".equals(finding.getStatus())));
        assertTrue(result.response().incompleteModules().contains("IGNORE"));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, summary(result, ".gitignore").analysisStatus());
    }

    @Test
    void unsafeContextsAndAnExistingButUnuploadedFileAreNotUsed() throws Exception {
        Result result = request(List.of(text(".dockerignore", "**\n"), text("compose.yml", """
                services:
                  remote:
                    build: https://example.invalid/SyntheticRemoteIgnoreNeverEcho
                  absolute:
                    build: /tmp/SyntheticPathIgnoreNeverEcho
                  local:
                    build:
                      context: .
                      dockerfile: pom.xml
                """)), "ignore-no-host-lookups");

        assertTrue(has(result, "IGNORE-002", "NOT_CHECKED", "compose.yml"));
        assertFalse(ignore(result).stream().anyMatch(finding -> "IGNORE-002".equals(finding.getRuleId()) && "PASS".equals(finding.getStatus())));
        assertFalse(result.body().contains("SyntheticRemoteIgnoreNeverEcho"));
        assertFalse(result.body().contains("SyntheticPathIgnoreNeverEcho"));
    }

    @Test
    void missingIgnoreInputIsNotACleanScan() throws Exception {
        Result result = request(List.of(text("readme.txt", "No policies.")), "ignore-missing");
        assertEquals("NOT_CHECKED", moduleStatus(result, "IGNORE"));
        assertTrue(has(result, "IGNORE.NOT_CHECKED", "NOT_CHECKED", null));
        assertTrue(result.response().notCheckedModules().contains("IGNORE"));
    }

    private Result fixture(String name) throws Exception {
        List<MockMultipartFile> files = new ArrayList<>();
        for (String path : PATHS) {
            String fixturePath = path.endsWith(".gitignore") ? path + ".fixture" : path;
            files.add(new MockMultipartFile("files", path, "text/plain",
                    Files.readAllBytes(Path.of("src/test/resources/ignore-analysis", name, fixturePath))));
        }
        return request(files, "ignore-" + name);
    }

    private Result request(List<MockMultipartFile> files, String name) throws Exception {
        var request = multipart("/api/projects/analyze/files");
        files.forEach(request::file);
        String body = mvc.perform(request.param("projectName", name)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new Result(body, mapper.readValue(body, ProjectAnalysisResponse.class));
    }

    private MockMultipartFile text(String path, String content) {
        return new MockMultipartFile("files", path, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    private void assertNoFixtureValues(Result result) {
        assertFalse(result.body().contains("SyntheticTask06DemoCredentialNeverEcho!23"));
        assertFalse(result.body().contains("SyntheticTask06PatternNeverEcho"));
        assertTrue(ignore(result).stream().allMatch(finding -> finding.getMaskedEvidence() == null
                || finding.getMaskedEvidence().endsWith("(withheld)")));
    }

    private List<Finding> ignore(Result result) {
        return result.response().findings().stream().filter(finding -> "IGNORE".equals(finding.getCategory())).toList();
    }

    private boolean has(Result result, String rule, String status, String path) {
        return ignore(result).stream().anyMatch(finding -> rule.equals(finding.getRuleId()) && status.equals(finding.getStatus())
                && java.util.Objects.equals(path, finding.getFilePath()));
    }

    private ProjectFileSummary summary(Result result, String path) {
        return result.response().inventory().stream().filter(file -> path.equals(file.path())).findFirst().orElseThrow();
    }

    private String moduleStatus(Result result, String module) {
        return result.response().modules().stream().filter(item -> module.equals(item.module())).findFirst().orElseThrow().status();
    }

    private record Result(String body, ProjectAnalysisResponse response) { }
}
