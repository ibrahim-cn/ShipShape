package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthReliabilityAnalysisServiceTest {
    private static final Set<String> RULES = Set.of(
            "HEALTH-001", "HEALTH-002", "HEALTH-003", "HEALTH-004",
            "RELIABILITY-001", "RELIABILITY-002", "RELIABILITY-003"
    );

    private final ProjectInputService input = new ProjectInputService();
    private final HealthReliabilityAnalysisService service = new HealthReliabilityAnalysisService(
            new ComposeAnalysisService(), new DockerfileAnalysisService()
    );

    @Test
    void riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth() throws Exception {
        List<Finding> findings = fixture("risky", List.of("application-prod.yml", "compose.yml", "Dockerfile"));

        assertTrue(has(findings, "HEALTH-001", "PASS", "application-prod.yml"));
        assertTrue(has(findings, "HEALTH-002", "WARNING", "application-prod.yml"));
        assertTrue(has(findings, "HEALTH-003", "WARNING", "application-prod.yml"));
        assertTrue(has(findings, "HEALTH-004", "WARNING", "application-prod.yml"));
        assertTrue(hasService(findings, "RELIABILITY-001", "WARNING", "api", "compose.yml"));
        assertTrue(hasService(findings, "RELIABILITY-001", "NOT_CHECKED", "db", "compose.yml"));
        assertTrue(hasService(findings, "RELIABILITY-002", "WARNING", "db", "compose.yml"));
        assertTrue(hasService(findings, "RELIABILITY-003", "WARNING", "api", "compose.yml"));
        assertTrue(hasService(findings, "RELIABILITY-003", "WARNING", "db", "compose.yml"));
        assertTrue(has(findings, "RELIABILITY-001", "WARNING", "Dockerfile"));
        assertTrue(findings.stream().allMatch(finding -> "HEALTH_RELIABILITY".equals(finding.getCategory())));
        assertTrue(findings.stream().noneMatch(finding -> "FAIL".equals(finding.getStatus())));
        assertSafe(findings);
    }

    @Test
    void correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile() throws Exception {
        List<Finding> findings = fixture("corrected",
                List.of("application-prod.properties", "compose.yml", "Dockerfile"));

        assertEquals(RULES, findings.stream().map(Finding::getRuleId).collect(java.util.stream.Collectors.toSet()));
        assertTrue(findings.stream().allMatch(finding -> "PASS".equals(finding.getStatus())));
        assertTrue(findings.stream().allMatch(finding -> finding.getLineNumber() != null && finding.getLineNumber() > 0));
        assertTrue(findings.stream().allMatch(finding -> finding.getMaskedEvidence() == null
                || finding.getMaskedEvidence().endsWith("(value withheld)")));
    }

    @Test
    void regressionScopesRemainNotCheckedAndDoNotLeakImportedOrContainerValues() throws Exception {
        List<Finding> findings = fixture("regression", List.of(
                "dev/application-dev.properties",
                "imported/application-prod.yaml",
                "container/compose.yml",
                "container/Dockerfile"
        ));

        assertTrue(has(findings, "HEALTH-001", "NOT_CHECKED", "dev/application-dev.properties"));
        assertTrue(has(findings, "HEALTH-004", "NOT_CHECKED", "dev/application-dev.properties"));
        assertTrue(has(findings, "HEALTH-001", "NOT_CHECKED", "imported/application-prod.yaml"));
        assertTrue(has(findings, "RELIABILITY-001", "NOT_CHECKED", "container/Dockerfile"));
        assertTrue(has(findings, "HEALTH_RELIABILITY.PARSE_ERROR", "NOT_CHECKED", "container/compose.yml"));
        assertTrue(findings.stream().noneMatch(finding -> Set.of("PASS", "WARNING", "FAIL", "ERROR")
                .contains(finding.getStatus())));
        assertSafe(findings);
    }

    @Test
    void developmentProfileSettingsDoNotContaminateProductionSiblings() {
        List<Finding> findings = analyze(List.of(
                text("config/application-dev.properties", """
                        management.endpoints.web.exposure.include=env
                        server.shutdown=immediate
                        """),
                text("config/application-prod.properties", """
                        management.endpoints.web.exposure.include=health
                        management.endpoint.health.probes.enabled=true
                        management.endpoint.health.show-details=never
                        management.endpoint.health.show-components=never
                        server.shutdown=graceful
                        spring.lifecycle.timeout-per-shutdown-phase=30s
                        """)
        ), "profiles");

        assertTrue(findings.stream()
                .filter(finding -> RULES.contains(finding.getRuleId()))
                .noneMatch(finding -> "NOT_CHECKED".equals(finding.getStatus())));
        assertTrue(findings.stream()
                .filter(finding -> RULES.contains(finding.getRuleId()))
                .allMatch(finding -> "PASS".equals(finding.getStatus())));
    }

    @ParameterizedTest
    @CsvSource({
            "PT0.000000001S, PASS",
            "PT0S, WARNING",
            "PT-0.000000001S, WARNING",
            "P7D, PASS",
            "P7DT0.000000001S, WARNING",
            "PT9223372036854775807S, WARNING",
            "604800000000000ns, PASS",
            "18446744074s, WARNING"
    })
    void gracefulShutdownUsesExactBoundedDurations(String timeout, String expectedStatus) {
        List<Finding> findings = analyze(List.of(text("application-prod.properties", """
                server.shutdown=graceful
                spring.lifecycle.timeout-per-shutdown-phase=%s
                """.formatted(timeout))), "shutdown-timing");

        assertTrue(has(findings, "HEALTH-004", expectedStatus, "application-prod.properties"));
    }

    @ParameterizedTest
    @CsvSource({
            "1ms2us, 1ms1999ns, PASS",
            "1001000ns, 1001us, WARNING",
            "168h1ns, 1s, WARNING"
    })
    void containerHealthchecksCompareDurationsAtNanosecondPrecision(String interval, String timeout,
                                                                    String expectedStatus) {
        List<Finding> findings = analyze(List.of(
                text("compose.yml", """
                        services:
                          api:
                            image: example/api:1.0
                            healthcheck:
                              test: ["CMD", "true"]
                              interval: %s
                              timeout: %s
                        """.formatted(interval, timeout)),
                text("Dockerfile", """
                        FROM node:20
                        HEALTHCHECK --interval=%s --timeout=%s CMD true
                        """.formatted(interval, timeout))
        ), "healthcheck-timing");

        assertTrue(hasService(findings, "RELIABILITY-001", expectedStatus, "api", "compose.yml"));
        assertTrue(has(findings, "RELIABILITY-001", expectedStatus, "Dockerfile"));
    }

    @Test
    void dependencyOnUnknownTargetRemainsNotChecked() {
        List<Finding> findings = analyze(List.of(
                text("compose.yml", """
                        services:
                          api:
                            image: example/api:1.0
                            healthcheck:
                              test: ["CMD", "curl", "-f", "http://localhost/health"]
                              interval: 30s
                              timeout: 5s
                              retries: 3
                            depends_on:
                              external:
                                condition: service_healthy
                            deploy:
                              resources:
                                limits:
                                  memory: 256M
                        """)
        ), "external-dependency");

        assertTrue(hasService(findings, "RELIABILITY-002", "NOT_CHECKED", "external", "compose.yml"));
    }

    @Test
    void missingInputsAreNotACleanScan() {
        List<Finding> findings = analyze(List.of(text("README.md", "No configuration here.")), "missing");

        assertEquals(3, findings.stream().filter(finding -> finding.getRuleId().endsWith(".NOT_CHECKED")).count());
        assertTrue(findings.stream().noneMatch(finding -> RULES.contains(finding.getRuleId())));
        assertTrue(findings.stream().noneMatch(finding -> "PASS".equals(finding.getStatus())));
    }

    @Test
    void malformedAndSensitiveValuesStayOutOfFindings() {
        List<Finding> findings = analyze(List.of(
                text("application-prod.yaml", """
                        management.endpoints.web.exposure.include: !!python/object:os.system SyntheticHealthTagNeverEcho
                        management.endpoint.health.roles: SyntheticHealthRoleNeverEcho
                        """),
                text("compose.yml", """
                        services:
                          api:
                            image: example/api:1.0
                            healthcheck:
                              test: ["CMD", "curl", "SyntheticHealthCommandNeverEcho"]
                              interval: SyntheticHealthIntervalNeverEcho
                            depends_on:
                              db:
                                condition: service_healthy
                        """),
                text("Dockerfile", """
                        FROM node:20
                        HEALTHCHECK --interval=SyntheticHealthDockerNeverEcho CMD true
                        CMD ["node", "server.js"]
                        """)
        ), "security");

        assertTrue(has(findings, "HEALTH_RELIABILITY.PARSE_ERROR", "NOT_CHECKED", "application-prod.yaml"));
        assertTrue(has(findings, "RELIABILITY-001", "WARNING", "compose.yml"));
        assertTrue(has(findings, "RELIABILITY-001", "WARNING", "Dockerfile"));
        assertSafe(findings);
    }

    @Test
    void placeholdersAndFrameworkDefaultsRemainUnresolved() {
        List<Finding> findings = analyze(List.of(
                text("application-prod.properties", """
                        management.endpoints.web.exposure.include=${HEALTH_ENDPOINTS}
                        management.endpoint.health.show-details=when-authorized
                        server.shutdown=graceful
                        spring.lifecycle.timeout-per-shutdown-phase=${SHUTDOWN_TIMEOUT}
                        """)
        ), "unresolved");

        assertTrue(has(findings, "HEALTH-001", "NOT_CHECKED", "application-prod.properties"));
        assertTrue(has(findings, "HEALTH-002", "NOT_CHECKED", "application-prod.properties"));
        assertTrue(has(findings, "HEALTH-003", "NOT_CHECKED", "application-prod.properties"));
        assertTrue(has(findings, "HEALTH-004", "NOT_CHECKED", "application-prod.properties"));
        assertTrue(findings.stream().noneMatch(finding -> "PASS".equals(finding.getStatus())));
    }

    @Test
    void oversizedInputsAreBoundedAndReportedWithoutEchoingContent() {
        List<Finding> findings = analyze(List.of(
                text("compose.yml", "services:\n  api:\n    image: " + "x".repeat(200_001)),
                text("application-prod.properties", "debug=" + "x".repeat(200_001))
        ), "limits");

        assertTrue(has(findings, "HEALTH_RELIABILITY.LIMIT", "NOT_CHECKED", "compose.yml"));
        assertTrue(has(findings, "HEALTH_RELIABILITY.LIMIT", "NOT_CHECKED", "application-prod.properties"));
        assertTrue(findings.stream().noneMatch(finding -> "PASS".equals(finding.getStatus())));
        assertSafe(findings);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "cpus: 1024.0000000000000000|PASS",
            "cpus: 1024.0000000000000001|WARNING",
            "cpus: 0.50000000000000001, deploy: {resources: {limits: {cpus: 0.5}}}|WARNING",
            "mem_limit: 9223372036854775807.0|PASS",
            "mem_limit: 9223372036854775808.0|WARNING"
    })
    void resourceBoundariesUseTheExactYamlDecimal(String declaration, String status) {
        var findings = analyze(List.of(text("compose.yml", "services:\n  api: {" + declaration + "}\n")), "decimal-limits");
        var finding = findings.stream().filter(item -> "RELIABILITY-003".equals(item.getRuleId())).findFirst().orElseThrow();
        assertEquals(status, finding.getStatus());
        assertEquals("compose.yml", finding.getFilePath());
        assertEquals(2, finding.getLineNumber());
    }

    @Test
    void profileDocumentsRemainIndependentAndSameRankConflictsAreUnresolved() {
        MultipartFile properties = text("application.properties", """
                spring.config.activate.on-profile=prod
                management.endpoints.web.exposure.include=health
                #---
                spring.config.activate.on-profile=production
                management.endpoints.web.exposure.include=env
                """);
        MultipartFile yaml = text("application.yml", """
                spring.config.activate.on-profile: production
                management.endpoints.web.exposure.include: info
                """);
        for (var files : List.of(List.of(properties, yaml), List.of(yaml, properties))) {
            var findings = analyze(files, "profile-documents").stream()
                    .filter(item -> "HEALTH-001".equals(item.getRuleId())).toList();
            assertEquals(2, findings.size());
            assertEquals(List.of("PASS", "NOT_CHECKED"), findings.stream().map(Finding::getStatus).toList());
            assertEquals(List.of("application.properties", "application.yml"), findings.stream().map(Finding::getFilePath).toList());
            assertEquals(List.of(2, 2), findings.stream().map(Finding::getLineNumber).toList());
        }
    }

    @Test
    void fileDeclarationAndTokenCapsPreserveInventoryAttribution() {
        String prefix = "FROM a:1\nHEALTHCHECK ";
        String options = "--interval=30s --timeout=5s CMD ";
        String atCharCap = options + "p".repeat(4096 - options.length());
        String atTokenCap = options + "x ".repeat(124) + "x";
        String valid = prefix + options + "probe\n#";
        List<MultipartFile> files = List.of(
                text("char-cap/Dockerfile", prefix + atCharCap),
                text("char-over/Dockerfile", prefix + atCharCap + "p"),
                text("token-cap/Dockerfile", prefix + atTokenCap),
                text("token-over/Dockerfile", prefix + atTokenCap + " x"),
                text("file-cap/Dockerfile", valid + "x".repeat(100_000 - valid.length())),
                text("file-over/Dockerfile", valid + "x".repeat(100_001 - valid.length())),
                text("parse/compose.yml", "services: ["),
                text("file-over/compose.yml", "#" + "x".repeat(200_000))
        );
        var assessment = service.evaluate(input.buildContext(files, "inventory"));
        for (var folder : List.of("char-cap", "token-cap", "file-cap")) {
            String path = folder + "/Dockerfile";
            assertTrue(has(assessment.findings(), "RELIABILITY-001", "PASS", path));
            assertTrue(assessment.files().contains(new ProjectAnalyzerFileResult(path, FileAnalysisStatus.ANALYZED)));
        }
        for (var path : List.of("char-over/Dockerfile", "token-over/Dockerfile", "file-over/Dockerfile", "file-over/compose.yml")) {
            assertTrue(has(assessment.findings(), "HEALTH_RELIABILITY.LIMIT", "NOT_CHECKED", path));
            assertTrue(assessment.files().contains(new ProjectAnalyzerFileResult(path, FileAnalysisStatus.NOT_ANALYZED)));
        }
        assertTrue(assessment.files().contains(new ProjectAnalyzerFileResult("parse/compose.yml", FileAnalysisStatus.PARSE_ERROR)));
    }

    private List<Finding> fixture(String name, List<String> paths) throws Exception {
        List<MultipartFile> files = new ArrayList<>();
        for (String path : paths) {
            files.add(new MockMultipartFile("files", path, "text/plain",
                    Files.readAllBytes(Path.of("src/test/resources/health-reliability", name, path))));
        }
        return analyze(files, "health-" + name);
    }

    private List<Finding> analyze(List<MultipartFile> files, String name) {
        ProjectContext context = input.buildContext(files, name);
        return service.analyze(context);
    }

    private static MockMultipartFile text(String path, String content) {
        return new MockMultipartFile("files", path, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean has(List<Finding> findings, String rule, String status, String path) {
        return findings.stream().anyMatch(finding -> rule.equals(finding.getRuleId())
                && status.equals(finding.getStatus()) && Objects.equals(path, finding.getFilePath()));
    }

    private static boolean hasService(List<Finding> findings, String rule, String status,
                                      String service, String path) {
        return findings.stream().anyMatch(finding -> rule.equals(finding.getRuleId())
                && status.equals(finding.getStatus()) && service.equals(finding.getServiceIdentifier())
                && Objects.equals(path, finding.getFilePath()));
    }

    private static void assertSafe(List<Finding> findings) {
        for (Finding finding : findings) {
            String combined = String.join(" ", List.of(
                    String.valueOf(finding.getRuleId()), String.valueOf(finding.getName()),
                    String.valueOf(finding.getExplanation()), String.valueOf(finding.getSuggestedAction()),
                    String.valueOf(finding.getRecommendation()), String.valueOf(finding.getFilePath()),
                    String.valueOf(finding.getMaskedEvidence())
            ));
            assertFalse(combined.contains("SyntheticHealth"));
            assertFalse(combined.contains("SyntheticHealthImportNeverEcho"));
        }
    }
}
