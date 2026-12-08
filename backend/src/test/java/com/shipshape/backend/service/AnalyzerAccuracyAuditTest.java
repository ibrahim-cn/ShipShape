package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AnalyzerAccuracyAuditTest {
    @Test
    void deploymentWithCustomConditionDoesNotPassValidationGating() {
        String workflow = """
                on: workflow_dispatch
                jobs:
                  verify:
                    runs-on: ubuntu-latest
                    steps:
                      - run: mvn verify
                  stage:
                    needs: verify
                    if: ${{ always() }}
                    runs-on: ubuntu-latest
                    environment: staging
                    steps:
                      - run: echo staging
                """;
        var findings = new PipelineProjectAnalyzer(new SecretDetectionService()).analyze(
                project(file(".github/workflows/verify.yml", ProjectFileType.CI_CONFIG, workflow)));
        assertThat(findings).filteredOn(f -> "CICD-008".equals(f.getRuleId()))
                .extracting(Finding::getStatus).containsOnly(FindingStatus.NOT_CHECKED);
    }

    @Test
    void npmShrinkwrapTakesPrecedenceOverCompatiblePackageLock() {
        var manifest = file("package.json", ProjectFileType.PACKAGE_MANIFEST, """
                {"dependencies":{"example-library":"1.0.0"}}
                """);
        String lock = """
                {"lockfileVersion":3,"packages":{"":{"dependencies":{"example-library":"1.0.0"}},
                 "node_modules/example-library":{"version":"%s"}}}
                """;
        var findings = new DependencyAnalysisService().analyze(project(manifest,
                file("npm-shrinkwrap.json", ProjectFileType.PACKAGE_MANIFEST, lock.formatted("2.0.0")),
                file("package-lock.json", ProjectFileType.PACKAGE_MANIFEST, lock.formatted("1.0.0"))));
        assertThat(findings).filteredOn(f -> "DEP-003".equals(f.getRuleId()))
                .extracting(Finding::getStatus).containsOnly(FindingStatus.FAIL);
    }

    @Test
    void composeBareVariablesAreUnresolved() {
        var findings = new ComposeAnalysisService().analyze("compose.yaml", """
                services:
                  web:
                    image: nginx:$TAG
                    user: $APP_USER
                    network_mode: $NETWORK_MODE
                    ports: ["$HOST_PORT:8080"]
                    volumes: ["$APP_DATA:/data"]
                """).getFindings();
        for (String rule : List.of("COMPOSE-002", "COMPOSE-004", "COMPOSE-006", "COMPOSE-007", "COMPOSE-010")) {
            assertThat(findings).filteredOn(f -> rule.equals(f.getRuleId()))
                    .extracting(Finding::getStatus).as(rule).containsOnly(FindingStatus.NOT_CHECKED);
        }
    }

    @Test
    void composeExplicitLoopbackWithAnAssignedHostPortIsNotAReportedWildcard() {
        var findings = new ComposeAnalysisService().analyze("compose.yaml", """
                services:
                  web:
                    image: nginx:1.28
                    ports: ['127.0.0.1::8080', '[::1]::8081', {host_ip: '::1', target: 8082}]
                """).getFindings();
        assertThat(findings).filteredOn(f -> "COMPOSE-007".equals(f.getRuleId())).hasSize(3)
                .allSatisfy(f -> {
                    assertThat(f.getStatus()).isEqualTo(FindingStatus.WARNING);
                    assertThat(f.getExplanation()).contains("loopback").doesNotContain("all interfaces");
                });
    }

    @Test
    void composeRetainsWindowsDriveAsPartOfTheBindSource() {
        var findings = new ComposeAnalysisService().analyze("compose.yaml", """
                services:
                  web:
                    image: nginx:1.28
                    volumes: ['C:/work:/data:ro']
                """).getFindings();
        assertThat(findings).filteredOn(f -> "COMPOSE-010".equals(f.getRuleId())).singleElement()
                .extracting(Finding::getStatus).isEqualTo(FindingStatus.PASS);
    }

    @Test
    void composeShellHealthcheckRequiresOneCommandString() {
        var findings = new ComposeAnalysisService().analyze("compose.yaml", """
                services:
                  web:
                    image: nginx:1.28
                    healthcheck:
                      test: ["CMD-SHELL", "test -e /tmp/ready", "unexpected"]
                """).getFindings();
        assertThat(findings).filteredOn(f -> "COMPOSE-008".equals(f.getRuleId()))
                .extracting(Finding::getStatus).containsOnly(FindingStatus.FAIL);
    }

    @Test
    void composeRecognizesTheRootGroupWithoutClaimingRootUid() {
        var findings = new ComposeAnalysisService().analyze("compose.yaml", """
                services:
                  web:
                    image: nginx:1.28
                    user: "1000:0"
                """).getFindings();
        assertThat(findings).filteredOn(f -> "COMPOSE-004".equals(f.getRuleId()))
                .extracting(Finding::getStatus).containsOnly(FindingStatus.WARNING);
    }

    @Test
    void dockerfileEmptyExecFormDoesNotPassAsAnExplicitStartupCommand() {
        var findings = new DockerfileAnalysisService().analyze("FROM alpine:3.22\nCMD [ ]\n").getFindings();
        assertThat(findings).filteredOn(f -> "DOCKER-005".equals(f.getRuleId()))
                .extracting(Finding::getStatus).containsOnly(FindingStatus.WARNING);
    }

    @Test
    void passwordOnlyConnectionUrlProducesMaskedFinding() {
        var result = new SecretDetectionService().scan(".env", ProjectFileType.CONFIG,
                "CACHE_URL=redis://:audit-fixture-value@cache.example.invalid:6379\n");
        assertThat(result.findings()).filteredOn(f -> "SECRET-006".equals(f.getRuleId()))
                .singleElement().satisfies(f -> {
                    assertThat(f.getStatus()).isEqualTo(FindingStatus.FAIL);
                    assertThat(f.getMaskedEvidence()).doesNotContain("audit-fixture-value");
                });
    }

    @Test
    void dockerLegacyEnvValueIsNotParsedAsMultipleDeclarations() {
        String content = "FROM alpine:3.22\nENV APP_LABEL One TWO Three\nRUN echo ${TWO}\n";
        var result = new EnvironmentConfigurationService().analyze(project(file("Dockerfile", ProjectFileType.DOCKERFILE, content)));
        assertThat(result.findings()).filteredOn(f -> "ENV-002".equals(f.getRuleId()))
                .singleElement().satisfies(f -> {
                    assertThat(f.getStatus()).isEqualTo(FindingStatus.WARNING);
                    assertThat(f.getLineNumber()).isEqualTo(3);
                });
    }

    private static ProjectFile file(String path, ProjectFileType type, String text) {
        return new ProjectFile(path, type, text.length(), true, text);
    }

    private static ProjectContext project(ProjectFile... files) {
        return new ProjectContext("TEST", "fixture", List.of(files));
    }
}
