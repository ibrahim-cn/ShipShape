package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IgnoreFileAnalysisServiceTest {
    private final IgnoreFileAnalysisService service = new IgnoreFileAnalysisService(
            new ComposeAnalysisService(), new DockerfileAnalysisService());
    private final ProjectInputService input = new ProjectInputService();

    @Test
    void deeperGitPolicyWinsButDoesNotApplyToSiblingDirectories() {
        List<Finding> findings = analyze(".gitignore", "*.js\n!src/main.js\n",
                "src/.gitignore", "main.js\n", "src/main.js", "const x = 1;\n",
                "lib/.gitignore", "!*.js\n", "lib/src/main.js", "const x = 2;\n");

        assertTrue(has(findings, "IGNORE-006", "WARNING", "src/.gitignore"));
        assertTrue(has(findings, "IGNORE-006", "PASS", "lib/.gitignore"));
        assertFalse(has(findings, "IGNORE-006", "WARNING", "lib/.gitignore"));
    }

    @Test
    void aGitChildCannotReopenAnExcludedParent() {
        List<Finding> findings = analyze(".gitignore", "/app/\n!/app/src/main.js\n",
                "app/.gitignore", "!.env\n!src/main.js\n", "app/.env", "APP_NAME=synthetic\n",
                "app/src/main.js", "const x = 1;\n");

        assertTrue(has(findings, "IGNORE-003", "PASS", "app/.gitignore"));
        assertFalse(has(findings, "IGNORE-003", "WARNING", "app/.gitignore"));
        Finding warning = find(findings, "IGNORE-006", "WARNING", ".gitignore");
        assertEquals(1, warning.getLineNumber());
    }

    @Test
    void uncheckedParentPolicyDoesNotLeadToAChildPass() {
        List<Finding> findings = analyze(".gitignore", "[unterminated\n",
                "app/.gitignore", ".env\n", "app/.env", "APP_NAME=synthetic\n");
        assertTrue(has(findings, "IGNORE.PARSE_ERROR", "NOT_CHECKED", ".gitignore"));
        assertTrue(has(findings, "IGNORE-003", "NOT_CHECKED", "app/.gitignore"));
        assertFalse(has(findings, "IGNORE-003", "PASS", "app/.gitignore"));
    }

    @Test
    void resolvesRelativeComposeContextAndDockerfileOutsideItWithoutMixingBuilds() {
        List<Finding> findings = analyze("deploy/compose.yml", """
                services:
                  api:
                    build:
                      context: ../api
                      dockerfile: ../containers/App.Dockerfile
                  worker:
                    build: ../worker
                """,
                "api/.dockerignore", "\n", "api/.env", "APP_NAME=synthetic\n", "api/package.json", "{}",
                "containers/App.Dockerfile", "FROM node:20-alpine\nCOPY package.json /app/\n",
                "containers/App.Dockerfile.dockerignore", ".env\npackage.json\n",
                "worker/Dockerfile", "FROM alpine:3.20\n", "worker/.dockerignore", "\n",
                "worker/.env", "APP_NAME=synthetic\n");

        assertTrue(has(findings, "IGNORE-002", "PASS", "containers/App.Dockerfile.dockerignore"));
        assertTrue(has(findings, "IGNORE-002", "PASS", "worker/.dockerignore"));
        assertTrue(has(findings, "IGNORE-006", "WARNING", "containers/App.Dockerfile.dockerignore"));
        assertFalse(has(findings, "IGNORE-003", "FAIL", "containers/App.Dockerfile.dockerignore"));
        assertTrue(has(findings, "IGNORE-003", "FAIL", "worker/.dockerignore"));
    }

    @Test
    void malformedDockerfileSpecificPolicyDoesNotFallBackToTheRootPolicy() {
        List<Finding> findings = analyze("Dockerfile", "FROM alpine:3.20\n", ".env", "APP_NAME=synthetic\n",
                ".dockerignore", ".env\n", "Dockerfile.dockerignore", "[bad\n");

        assertTrue(has(findings, "IGNORE.PARSE_ERROR", "NOT_CHECKED", "Dockerfile.dockerignore"));
        assertTrue(has(findings, "IGNORE-002", "NOT_CHECKED", "Dockerfile.dockerignore"));
        assertFalse(has(findings, "IGNORE-002", "PASS", ".dockerignore"));
        assertFalse(findings.stream().anyMatch(finding -> "IGNORE-003".equals(finding.getRuleId())));
    }

    @Test
    void aValidEmptyDockerfileSpecificPolicyOverridesAnExcludingRootPolicy() {
        List<Finding> findings = analyze("Dockerfile", "FROM alpine:3.20\n", ".env", "APP_NAME=synthetic\n",
                ".dockerignore", "**\n", "Dockerfile.dockerignore", "# intentionally empty\n");

        assertTrue(has(findings, "IGNORE-002", "PASS", "Dockerfile.dockerignore"));
        assertTrue(has(findings, "IGNORE-003", "FAIL", "Dockerfile.dockerignore"));
    }

    @Test
    void unsupportedBuildContextsDoNotUseFallbacksOrUnuploadedHostFiles() {
        List<Finding> findings = analyze(".dockerignore", "**\n", "Dockerfile", "FROM alpine:3.20\n", "compose.yml", """
                services:
                  absolute:
                    build: /tmp/SyntheticContextNeverEcho
                  escaping:
                    build: ../SyntheticContextNeverEcho
                  unknown:
                    build: ./not-uploaded
                  dynamic:
                    build: ${BUILD_CONTEXT}
                  remote:
                    build: https://example.invalid/SyntheticRemoteNeverEcho
                  file:
                    build:
                      context: .
                      dockerfile: ./pom.xml
                """);
        long unresolved = findings.stream().filter(finding -> "IGNORE-002".equals(finding.getRuleId())
                && "NOT_CHECKED".equals(finding.getStatus()) && "compose.yml".equals(finding.getFilePath())).count();
        assertEquals(6, unresolved);
        assertFalse(has(findings, "IGNORE-002", "PASS", ".dockerignore"));
        for (Finding finding : findings) {
            assertFalse(finding.getExplanation().contains("NeverEcho"));
        }
    }

    @Test
    void matchesLiteralCopyAndAddButNotOtherStagesOrUnknownInputs() {
        List<Finding> findings = analyze("Dockerfile", """
                FROM node:20-alpine AS base
                COPY ["package.json", "./"]
                ADD --chmod=644 stable.txt /app/
                FROM node:20-alpine
                COPY --from=base /app/stable.txt /app/
                COPY ${UNKNOWN_PATH} /app/
                """,
                ".dockerignore", "stable.txt\n", "package.json", "{}", "stable.txt", "fixed input\n");

        assertTrue(has(findings, "IGNORE-006", "WARNING", ".dockerignore"));
        assertTrue(has(findings, "IGNORE-006", "NOT_CHECKED", ".dockerignore"));
        assertFalse(has(findings, "IGNORE-006", "PASS", ".dockerignore"));
    }

    @Test
    void intentionallyPublicDotenvExamplesDoNotCountAsCredentialCandidates() {
        List<Finding> findings = analyze("Dockerfile", "FROM alpine:3.20\n",
                ".dockerignore", ".env\n.env.*\n*.env\n*.pem\n*.key\ncredentials.json\nid_rsa\n!*.example\n",
                ".env.example", "APP_NAME=\n", "private.pem.example", "public placeholder\n");

        assertTrue(has(findings, "IGNORE-003", "PASS", ".dockerignore"));
        assertFalse(has(findings, "IGNORE-003", "FAIL", ".dockerignore"));
    }

    @Test
    void matchingAndFindingBudgetsReportIncompleteCoverage() {
        List<Finding> expensive = analyze(".gitignore", ("a*".repeat(120) + "Z\n").repeat(350));
        assertTrue(has(expensive, "IGNORE.LIMIT", "NOT_CHECKED", null));
        assertFalse(has(expensive, "IGNORE-003", "PASS", ".gitignore"));

        List<MockMultipartFile> many = new ArrayList<>();
        for (int index = 0; index < 70; index++) {
            many.add(file("scope-" + index + "/.gitignore", "# no exclusions\n"));
        }
        List<Finding> capped = service.analyze(input.buildContext(List.copyOf(many), "ignore-limits"));
        assertEquals(240, capped.size());
        assertTrue(has(capped, "IGNORE.LIMIT", "NOT_CHECKED", null));
    }

    private List<Finding> analyze(String... pairs) {
        List<MockMultipartFile> files = new ArrayList<>();
        for (int index = 0; index < pairs.length; index += 2) {
            files.add(file(pairs[index], pairs[index + 1]));
        }
        return service.analyze(input.buildContext(List.copyOf(files), "ignore-service"));
    }

    private MockMultipartFile file(String path, String content) {
        return new MockMultipartFile("files", path, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    private boolean has(List<Finding> findings, String rule, String status, String path) {
        return findings.stream().anyMatch(finding -> rule.equals(finding.getRuleId()) && status.equals(finding.getStatus())
                && java.util.Objects.equals(path, finding.getFilePath()));
    }

    private Finding find(List<Finding> findings, String rule, String status, String path) {
        return findings.stream().filter(finding -> rule.equals(finding.getRuleId()) && status.equals(finding.getStatus())
                && path.equals(finding.getFilePath())).findFirst().orElseThrow();
    }
}
