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
class DependencyAnalysisIntegrationTest {
    private static final Set<String> RULES = Set.of(
            "DEP-001", "DEP-002", "DEP-003", "DEP-004", "DEP-005", "DEP-006", "DEP-007", "DEP-008"
    );
    private static final List<String> RISKY = List.of("pom.xml", "package.json");
    private static final List<String> CORRECTED = List.of("pom.xml", "package.json", "package-lock.json");
    private static final List<String> REGRESSION = List.of(
            "inconsistent/package.json", "inconsistent/package-lock.json",
            "legacy/package.json", "legacy/package-lock.json",
            "workspace/package.json", "workspace/package-lock.json",
            "parent/pom.xml", "bom/pom.xml",
            "malformed/pom.xml", "malformed/package.json"
    );

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void riskyFixtureReportsAllEightRulesAndStaysRedacted() throws Exception {
        Result result = fixture("risky", RISKY);
        assertTrue(result.report().implementedModules().contains("DEPENDENCIES"));
        assertEquals("FAIL", module(result, "DEPENDENCIES"));
        assertTrue(result.report().incompleteModules().contains("DEPENDENCIES"));
        assertFalse(result.report().coverageComplete());
        assertEquals(RULES, dependencies(result).stream().map(Finding::getRuleId).collect(Collectors.toSet()));

        assertTrue(has(result, "DEP-001", "PASS", "pom.xml"));
        assertTrue(has(result, "DEP-001", "PASS", "package.json"));
        assertTrue(has(result, "DEP-002", "WARNING", "package.json"));
        assertTrue(has(result, "DEP-003", "NOT_CHECKED", "package.json"));
        assertTrue(has(result, "DEP-004", "WARNING", "package.json"));
        assertTrue(has(result, "DEP-005", "WARNING", "pom.xml"));
        assertTrue(has(result, "DEP-006", "WARNING", "pom.xml"));
        assertTrue(has(result, "DEP-007", "FAIL", "pom.xml"));
        assertTrue(has(result, "DEP-008", "FAIL", "pom.xml"));
        assertTrue(has(result, "DEP-008", "WARNING", "package.json"));
        assertEquals(ProjectFileType.PACKAGE_MANIFEST, inventory(result, "pom.xml").type());
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, "pom.xml").analysisStatus());
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, "package.json").analysisStatus());
        assertRedacted(result, "2.0.0-SNAPSHOT", "[1.0,2.0)", "duplicate-library", "unversioned-library",
                "alpha", "beta", "risky-dependencies");
    }

    @Test
    void correctedFixturePassesAllEightRulesThroughTheMultipartPipeline() throws Exception {
        Result result = fixture("corrected", CORRECTED);
        assertEquals("PASS", module(result, "DEPENDENCIES"));
        assertFalse(result.report().incompleteModules().contains("DEPENDENCIES"));
        assertFalse(result.report().notCheckedModules().contains("DEPENDENCIES"));
        assertEquals(RULES, dependencies(result).stream().map(Finding::getRuleId).collect(Collectors.toSet()));
        assertTrue(dependencies(result).stream().allMatch(finding -> "PASS".equals(finding.getStatus())),
                () -> dependencies(result).stream()
                        .map(finding -> finding.getRuleId() + " " + finding.getStatus() + " " + finding.getExplanation())
                        .toList().toString());
        for (String path : CORRECTED) {
            assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, path).analysisStatus(), path);
        }
        assertTrue(has(result, "DEP-001", "PASS", "package-lock.json"));
        assertTrue(has(result, "DEP-002", "PASS", "package-lock.json"));
        assertTrue(has(result, "DEP-003", "PASS", "package.json"));
        assertTrue(has(result, "DEP-004", "PASS", "package.json"));
        assertTrue(has(result, "DEP-005", "PASS", "pom.xml"));
        assertTrue(has(result, "DEP-006", "PASS", "pom.xml"));
        assertTrue(has(result, "DEP-007", "PASS", "pom.xml"));
        assertTrue(has(result, "DEP-008", "PASS", "pom.xml"));
        assertFalse(result.report().coverageComplete());
        assertRedacted(result, "alpha", "beta", "gamma", "delta", "library.version", "corrected-dependencies");
    }

    @Test
    void regressionScopesReportDriftUnsupportedWorkspacesManagementAndMalformedInput() throws Exception {
        Result result = fixture("regression", REGRESSION);
        assertEquals("FAIL", module(result, "DEPENDENCIES"));

        assertTrue(has(result, "DEP-002", "PASS", "inconsistent/package-lock.json"));
        assertTrue(has(result, "DEP-003", "FAIL", "inconsistent/package.json"));
        assertTrue(has(result, "DEP-004", "WARNING", "inconsistent/package.json"));

        assertTrue(has(result, "DEPENDENCIES.NOT_CHECKED", "NOT_CHECKED", "legacy/package-lock.json"));
        assertTrue(has(result, "DEP-001", "NOT_CHECKED", "legacy/package-lock.json"));
        assertTrue(has(result, "DEP-002", "NOT_CHECKED", "legacy/package.json"));

        for (String rule : List.of("DEP-002", "DEP-003", "DEP-004", "DEP-008")) {
            assertTrue(has(result, "workspace", rule), rule);
        }
        assertTrue(has(result, "DEP-007", "NOT_CHECKED", "parent/pom.xml"));
        assertTrue(has(result, "DEP-007", "NOT_CHECKED", "bom/pom.xml"));
        assertTrue(has(result, "DEP-001", "FAIL", "malformed/pom.xml"));
        assertTrue(has(result, "DEP-001", "FAIL", "malformed/package.json"));
        assertTrue(has(result, "DEP-008", "FAIL", "malformed/package.json"));

        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "legacy/package-lock.json").analysisStatus());
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "malformed/pom.xml").analysisStatus());
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "malformed/package.json").analysisStatus());
        assertEquals(FileAnalysisStatus.ANALYZED, inventory(result, "inconsistent/package-lock.json").analysisStatus());
        assertTrue(result.report().incompleteModules().contains("DEPENDENCIES"));
        assertRedacted(result, "SyntheticTask08", "synthetic_task08", "file:///etc/hostname", "inconsistent-lock",
                "legacy-lock", "workspace-root", "external-bom");
    }

    @Test
    void parserLimitsBinaryInputAndUnsupportedLockVersionsAreVisibleInCoverage() throws Exception {
        String oversizedPom = dependenciesPom(513);
        String deepJson = "{\"dependencies\":" + "{\"alpha\":".repeat(40) + "\"1.0.0\"" + "}".repeat(41);
        List<MockMultipartFile> files = List.of(
                text("limited/pom.xml", oversizedPom),
                text("deep/package.json", deepJson),
                new MockMultipartFile("files", "binary/pom.xml", "application/octet-stream", new byte[]{0, 1, 2}),
                text("unsupported/package.json", "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"1.0.0\"}}"),
                text("unsupported/package-lock.json", "{\"lockfileVersion\":4}")
        );
        Result result = request(files, "dependency-limits");
        assertEquals("NOT_CHECKED", module(result, "DEPENDENCIES"));
        assertTrue(has(result, "DEPENDENCIES.LIMIT", "NOT_CHECKED", "limited/pom.xml"));
        assertTrue(has(result, "DEPENDENCIES.LIMIT", "NOT_CHECKED", "deep/package.json"));
        assertTrue(has(result, "DEPENDENCIES.NOT_CHECKED", "NOT_CHECKED", "binary/pom.xml"));
        assertTrue(has(result, "DEPENDENCIES.NOT_CHECKED", "NOT_CHECKED", "unsupported/package-lock.json"));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "limited/pom.xml").analysisStatus());
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "deep/package.json").analysisStatus());
        assertEquals(FileAnalysisStatus.UNSUPPORTED, inventory(result, "binary/pom.xml").analysisStatus());
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory(result, "unsupported/package-lock.json").analysisStatus());
        assertTrue(has(result, "DEP-002", "NOT_CHECKED", "unsupported/package.json"));
        assertFalse(result.body().contains("pkg512"));
    }

    @Test
    void lockfileVersionOneAndTwoAreAcceptedThroughTheApi() throws Exception {
        for (int format : new int[]{1, 2}) {
            String lock = format == 1 ? """
                    {"name":"legacy-ok","version":"1.0.0","lockfileVersion":1,"requires":true,
                     "dependencies":{"alpha":{"version":"1.5.0"}}}
                    """ : """
                    {"name":"legacy-ok","version":"1.0.0","lockfileVersion":2,"requires":true,
                     "packages":{
                       "":{"name":"legacy-ok","version":"1.0.0","dependencies":{"alpha":"^1.0.0"}},
                       "node_modules/alpha":{"version":"1.5.0"}
                     }}
                    """;
            Result result = request(List.of(
                    text("legacy-ok/package.json",
                            "{\"name\":\"legacy-ok\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"^1.0.0\"}}"),
                    text("legacy-ok/package-lock.json", lock)
            ), "dependency-lock-" + format);
            assertEquals("PASS", module(result, "DEPENDENCIES"), "format " + format);
            assertTrue(has(result, "DEP-003", "PASS", "legacy-ok/package.json"), "format " + format);
            assertTrue(has(result, "DEP-004", "PASS", "legacy-ok/package.json"), "format " + format);
        }
    }

    private Result fixture(String name, List<String> paths) throws Exception {
        List<MockMultipartFile> files = new ArrayList<>();
        for (String path : paths) {
            files.add(text(path, Files.readString(Path.of("src/test/resources/dependency-analysis", name, path))));
        }
        return request(files, "dependency-" + name);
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

    private static String dependenciesPom(int count) {
        StringBuilder pom = new StringBuilder("<project xmlns=\"http://maven.apache.org/POM/4.0.0\">")
                .append("<modelVersion>4.0.0</modelVersion><artifactId>limited</artifactId><dependencies>");
        for (int index = 0; index < count; index++) {
            pom.append("<dependency><groupId>com.example</groupId><artifactId>pkg").append(index)
                    .append("</artifactId><version>1.0.0</version></dependency>");
        }
        return pom.append("</dependencies></project>").toString();
    }

    private static List<Finding> dependencies(Result result) {
        return result.report().findings().stream()
                .filter(finding -> "DEPENDENCIES".equals(finding.getCategory())).toList();
    }

    private static boolean has(Result result, String rule, String status, String path) {
        return dependencies(result).stream().anyMatch(finding -> rule.equals(finding.getRuleId())
                && status.equals(finding.getStatus()) && path.equals(finding.getFilePath()));
    }

    private static boolean has(Result result, String directory, String rule) {
        return dependencies(result).stream().anyMatch(finding -> rule.equals(finding.getRuleId())
                && "NOT_CHECKED".equals(finding.getStatus())
                && finding.getFilePath() != null && finding.getFilePath().startsWith(directory + "/"));
    }

    private static ProjectFileSummary inventory(Result result, String path) {
        return result.report().inventory().stream().filter(file -> path.equals(file.path())).findFirst().orElseThrow();
    }

    private static String module(Result result, String name) {
        return result.report().modules().stream().filter(item -> name.equals(item.module())).findFirst().orElseThrow().status();
    }

    private static void assertRedacted(Result result, String... markers) {
        for (String marker : markers) {
            assertFalse(result.body().contains(marker), "Response leaked marker: " + marker);
        }
    }

    private record Result(String body, ProjectAnalysisResponse report) { }
}
