package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnvironmentConfigurationServiceTest {
    private final EnvironmentConfigurationService service = new EnvironmentConfigurationService();

    @Test
    void validDotenvSyntaxProducesStructureAndDeclarationFindings() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult result = analyze(file(
                ".env", ProjectFileType.CONFIG,
                "# comment\nAPP_NAME=shipshape\nEMPTY=\nexport QUOTED=\"quoted value\"\n"
        ));

        assertTrue(hasRuleStatus(result, "ENV-001", FindingStatus.PASS));
        assertFalse(hasRuleStatus(result, "ENV-008", FindingStatus.WARNING));
        assertTrue(hasDeclaration(result, "APP_NAME"));
        assertTrue(hasDeclaration(result, "QUOTED"));
        assertTrue(hasEmptyDeclaration(result, "EMPTY"));
        assertEquals(1, result.dotenvFiles());
    }

    @Test
    void malformedDotenvLinesDoNotExposeContent() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult result = analyze(file(
                ".env", ProjectFileType.CONFIG,
                "BROKEN LINE\nKEY=\"unterminated\n"
        ));

        assertTrue(hasRuleStatus(result, "ENV-001", FindingStatus.WARNING));
        String serialized = serialized(result.findings());
        assertFalse(serialized.contains("BROKEN LINE"));
        assertFalse(serialized.contains("unterminated"));
    }

    @Test
    void dotenvCommentsAndSingleQuotesDoNotCreateReferences() {
        var result = analyze(file(".env", ProjectFileType.CONFIG, """
                EMPTY= # comment
                LITERAL='${NOT_A_LOOKUP}'
                INLINE=value # ${NOT_A_LOOKUP}
                BROKEN="quoted" trailing-input
                """));

        assertTrue(hasEmptyDeclaration(result, "EMPTY"));
        assertTrue(result.references().isEmpty());
        assertTrue(hasRuleStatus(result, "ENV-001", FindingStatus.WARNING));
        assertFalse(serialized(result.findings()).contains("trailing-input"));
    }

    @Test
    void invalidVariableNamesAreReportedOnlyForDotenvSyntax() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult dotenv = analyze(file(
                ".env", ProjectFileType.CONFIG, "1BAD_NAME=SyntheticInvalid!23\n"
        ));
        EnvironmentConfigurationService.EnvironmentAnalysisResult properties = analyze(file(
                "application.properties", ProjectFileType.CONFIG, "1BAD_NAME=SyntheticInvalid!23\n"
        ));

        assertTrue(hasRuleStatus(dotenv, "ENV-008", FindingStatus.WARNING));
        assertFalse(hasRule(properties, "ENV-008"));
        assertFalse(serialized(dotenv.findings()).contains("SyntheticInvalid!23"));
    }

    @Test
    void duplicatesWithinOneFileAreReportedButCrossFileOverridesAreAllowed() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult duplicate = analyze(file(
                ".env", ProjectFileType.CONFIG, "APP_NAME=first\nAPP_NAME=second\n"
        ));
        EnvironmentConfigurationService.EnvironmentAnalysisResult overrides = analyze(
                file(".env", ProjectFileType.CONFIG, "APP_NAME=first\n"),
                file(".env.production", ProjectFileType.CONFIG, "APP_NAME=second\n")
        );

        assertTrue(hasRuleStatus(duplicate, "ENV-006", FindingStatus.WARNING));
        assertFalse(hasRuleStatus(overrides, "ENV-006", FindingStatus.WARNING));
    }

    @Test
    void emptyVariableFailsOnlyWhenARequiredReferenceUsesIt() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult required = analyze(
                file(".env", ProjectFileType.CONFIG, "EMPTY_REQUIRED=\n"),
                file("application.properties", ProjectFileType.CONFIG,
                        "app.required=${EMPTY_REQUIRED:?SyntheticRequiredMessage!23}\n")
        );
        EnvironmentConfigurationService.EnvironmentAnalysisResult unusedEmpty = analyze(file(
                ".env", ProjectFileType.CONFIG, "EMPTY_OPTIONAL=\n"
        ));
        var allowedEmpty = analyze(
                file(".env", ProjectFileType.CONFIG, "PRESENT=\n"),
                file("compose.yml", ProjectFileType.COMPOSE,
                        "services:\n  api:\n    environment:\n      TARGET: '${PRESENT?MissingValue}'\n")
        );

        assertTrue(hasRuleStatus(required, "ENV-003", FindingStatus.FAIL));
        assertFalse(hasRuleStatus(unusedEmpty, "ENV-003", FindingStatus.FAIL));
        assertTrue(hasRuleStatus(allowedEmpty, "ENV-003", FindingStatus.PASS));
        assertFalse(serialized(required.findings()).contains("SyntheticRequiredMessage!23"));
    }

    @Test
    void exampleDeclarationsDoNotProveRuntimeDeclarations() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult exampleOnly = analyze(
                file(".env.example", ProjectFileType.CONFIG, "API_TOKEN=placeholder\n"),
                file("application.properties", ProjectFileType.CONFIG, "app.token=${API_TOKEN}\n")
        );
        EnvironmentConfigurationService.EnvironmentAnalysisResult declared = analyze(
                file(".env.example", ProjectFileType.CONFIG, "API_TOKEN=placeholder\n"),
                file(".env", ProjectFileType.CONFIG, "API_TOKEN=${API_TOKEN}\n"),
                file("application.properties", ProjectFileType.CONFIG, "app.token=${API_TOKEN}\n")
        );

        assertTrue(hasRuleStatus(exampleOnly, "ENV-002", FindingStatus.WARNING));
        assertTrue(hasRuleStatus(exampleOnly, "ENV-004", FindingStatus.NOT_CHECKED));
        assertTrue(hasRuleStatus(declared, "ENV-002", FindingStatus.PASS));
    }

    @Test
    void exampleConsistencyDetectsMissingDocumentationAndDrift() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult inconsistent = analyze(
                file(".env", ProjectFileType.CONFIG, "DOCUMENTED_ONLY=\n"),
                file(".env.example", ProjectFileType.CONFIG, "UNDOCUMENTED_ACTUAL=\n")
        );
        EnvironmentConfigurationService.EnvironmentAnalysisResult consistent = analyze(
                file(".env", ProjectFileType.CONFIG, "APP_NAME=shipshape\n"),
                file(".env.example", ProjectFileType.CONFIG, "APP_NAME=\n")
        );

        assertEquals(2, countRules(inconsistent, "ENV-004"));
        assertTrue(hasRuleStatus(consistent, "ENV-004", FindingStatus.PASS));
    }

    @Test
    void nestedRelativeEnvFilePathsResolveWithinUploadedProject() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult result = analyze(
                file("deploy/docker-compose.yml", ProjectFileType.COMPOSE,
                        "services:\n  api:\n    env_file: ./config/app.env\n"),
                file("deploy/config/app.env", ProjectFileType.CONFIG, "API_TOKEN=${API_TOKEN}\n")
        );

        assertTrue(hasRuleStatus(result, "ENV-005", FindingStatus.PASS));
        assertTrue(result.envFileReferences().stream()
                .anyMatch(reference -> "deploy/config/app.env".equals(reference.resolvedPath())));
    }

    @Test
    void missingRequiredOptionalAndDynamicEnvFilesAreDistinguished() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult result = analyze(file(
                "docker-compose.yml", ProjectFileType.COMPOSE,
                "services:\n  api:\n    env_file:\n"
                        + "      - path: ./config/missing.env\n        required: true\n"
                        + "      - path: ./config/optional.env\n        required: false\n"
                        + "      - ${DYNAMIC_ENV_FILE}\n"
        ));

        assertEquals(1, countRules(result, "ENV-005", FindingStatus.FAIL));
        assertEquals(1, countRules(result, "ENV-005", FindingStatus.PASS));
        assertEquals(1, countRules(result, "ENV-005", FindingStatus.NOT_CHECKED));
    }

    @Test
    void composeAndSpringSyntaxAreClassifiedWithoutExposingValues() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult result = analyze(
                file("docker-compose.yml", ProjectFileType.COMPOSE,
                        "services:\n  api:\n    environment:\n"
                                + "      A: ${COMPOSE_DEFAULT:-SyntheticComposeDefault!23}\n"
                                + "      B: ${COMPOSE_DASH-SyntheticDash!23}\n"
                                + "      C: ${COMPOSE_REQUIRED:?SyntheticComposeMessage!23}\n"),
                file("application.properties", ProjectFileType.CONFIG,
                        "spring.value=${SPRING_DEFAULT:SyntheticSpringDefault!23}\n")
        );

        assertTrue(hasReference(result, "COMPOSE_DEFAULT", EnvironmentConfigurationService.RefKind.DEFAULT));
        assertTrue(hasReference(result, "COMPOSE_DASH", EnvironmentConfigurationService.RefKind.DEFAULT));
        assertTrue(hasReference(result, "COMPOSE_REQUIRED", EnvironmentConfigurationService.RefKind.REQUIRED));
        assertTrue(hasReference(result, "SPRING_DEFAULT", EnvironmentConfigurationService.RefKind.DEFAULT));
        String serialized = serialized(result.findings());
        assertFalse(serialized.contains("SyntheticComposeDefault!23"));
        assertFalse(serialized.contains("SyntheticComposeMessage!23"));
        assertFalse(serialized.contains("SyntheticSpringDefault!23"));
    }

    @Test
    void servicesAndProfilesAreNotMatchedAcrossScopes() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult serviceScoped = analyze(file(
                "docker-compose.yml", ProjectFileType.COMPOSE,
                "services:\n  api:\n    environment:\n      SHARED: ${SHARED}\n"
                        + "  worker:\n    environment:\n      SHARED: declared\n"
        ));
        EnvironmentConfigurationService.EnvironmentAnalysisResult wrongProfile = analyze(
                file(".env.development", ProjectFileType.CONFIG, "PROFILE_SECRET=wrong-profile\n"),
                file("application.yml", ProjectFileType.CONFIG,
                        "spring:\n  config:\n    activate:\n      on-profile: production\n"
                                + "app:\n  dsn: ${PROFILE_SECRET}\n")
        );
        EnvironmentConfigurationService.EnvironmentAnalysisResult rightProfile = analyze(
                file(".env.production", ProjectFileType.CONFIG, "PROFILE_SECRET=${PROFILE_SECRET}\n"),
                file("application.yml", ProjectFileType.CONFIG,
                        "spring:\n  config:\n    activate:\n      on-profile: production\n"
                                + "app:\n  dsn: ${PROFILE_SECRET}\n")
        );

        assertTrue(hasRuleStatus(serviceScoped, "ENV-002", FindingStatus.WARNING));
        assertTrue(hasRuleStatus(wrongProfile, "ENV-002", FindingStatus.WARNING));
        assertTrue(hasRuleStatus(rightProfile, "ENV-002", FindingStatus.PASS));
    }

    @Test
    void referenceScopesDoNotUseSiblingFilesOrProfileOverridesForBaseDocuments() {
        var result = analyze(
                file("worker/.env", ProjectFileType.CONFIG, "SIBLING_VALUE=worker-only\n"),
                file(".env.production", ProjectFileType.CONFIG, "PROD_VALUE=production-only\n"),
                file("api/application.yml", ProjectFileType.CONFIG, """
                        app:
                          one: ${SIBLING_VALUE}
                          two: ${PROD_VALUE}
                        ---
                        app:
                          three: ${PROD_VALUE}
                        spring:
                          config:
                            activate:
                              on-profile: "production"
                        """)
        );

        assertEquals(2, countRules(result, "ENV-002", FindingStatus.WARNING));
        assertTrue(result.references().stream().anyMatch(reference ->
                "PROD_VALUE".equals(reference.name()) && "production".equals(reference.profile())));
    }

    @Test
    void profileSpecificPropertiesPreferMatchingDeclarations() {
        var result = analyze(
                file(".env", ProjectFileType.CONFIG, "REGION_CODE=\n"),
                file(".env.production", ProjectFileType.CONFIG, "REGION_CODE=available\n"),
                file("application-production.properties", ProjectFileType.CONFIG,
                        "app.region=${REGION_CODE:?SyntheticRequiredMessage!23}\n")
        );

        assertTrue(hasRuleStatus(result, "ENV-002", FindingStatus.PASS));
        assertTrue(hasRuleStatus(result, "ENV-003", FindingStatus.PASS));
    }

    @Test
    void composeLiteralEscapesAndNestedFallbacksAreNotTreatedAsResolvedRuntimeValues() {
        var result = analyze(file("compose.yml", ProjectFileType.COMPOSE, """
                services:
                  api:
                    environment:
                      ESCAPED: '$${NOT_A_LOOKUP}'
                      DEFAULTED: '${OPTIONAL:-${NESTED}}'
                """));

        assertFalse(hasReference(result, "NOT_A_LOOKUP", EnvironmentConfigurationService.RefKind.PLAIN));
        assertFalse(hasRuleStatus(result, "ENV-002", FindingStatus.WARNING));
        assertTrue(hasRuleStatus(result, "ENV-007", FindingStatus.NOT_CHECKED));
        assertTrue(hasRuleStatus(result, "ENV-007", FindingStatus.PASS));
    }

    @Test
    void sourceReferencesAreRecognizedForCommonRuntimes() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult result = analyze(
                file("src/App.ts", ProjectFileType.SOURCE,
                        "const a = process.env.FRONTEND_URL;\nconst b = process.env['CLIENT_ID'];\n"
                                + "const label = `${localVariable}`;\n"),
                file("src/app.py", ProjectFileType.SOURCE,
                        "token = os.environ['PY_TOKEN']\nother = os.getenv('PY_OTHER')\n"),
                file("src/App.java", ProjectFileType.SOURCE,
                        "String name = System.getenv(\"JAVA_HOST\");\n")
        );

        assertTrue(hasReference(result, "FRONTEND_URL", EnvironmentConfigurationService.RefKind.PLAIN));
        assertTrue(hasReference(result, "CLIENT_ID", EnvironmentConfigurationService.RefKind.PLAIN));
        assertTrue(hasReference(result, "PY_TOKEN", EnvironmentConfigurationService.RefKind.PLAIN));
        assertTrue(hasReference(result, "PY_OTHER", EnvironmentConfigurationService.RefKind.PLAIN));
        assertTrue(hasReference(result, "JAVA_HOST", EnvironmentConfigurationService.RefKind.PLAIN));
        assertFalse(hasReference(result, "localVariable", EnvironmentConfigurationService.RefKind.PLAIN));
    }

    @Test
    void boundedProcessingReportsIncompleteCoverage() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult longLine = analyze(file(
                ".env", ProjectFileType.CONFIG, "KEY=" + "a".repeat(2_100) + "\n"
        ));
        EnvironmentConfigurationService.EnvironmentAnalysisResult manyFindings = analyze(file(
                "application.properties", ProjectFileType.CONFIG, distinctReferences(45)
        ));

        assertTrue(hasRuleStatus(longLine, "ENVIRONMENT.LIMIT", FindingStatus.NOT_CHECKED));
        assertTrue(hasRuleStatus(manyFindings, "ENVIRONMENT.LIMIT", FindingStatus.NOT_CHECKED));
        assertEquals(40, manyFindings.findings().stream()
                .filter(finding -> "application.properties".equals(finding.getFilePath())).count());
        assertEquals(FileAnalysisStatus.PARSE_ERROR, manyFindings.fileStatuses().get("application.properties"));
    }

    @Test
    void projectFindingLimitPreservesEarlierFindingsAndMarksCoverageIncomplete() {
        ProjectFile[] files = IntStream.range(0, 7)
                .mapToObj(index -> file("app" + index + "/application.properties", ProjectFileType.CONFIG,
                        distinctReferences(35)))
                .toArray(ProjectFile[]::new);

        var result = analyze(files);

        assertEquals(200, result.findings().size());
        assertTrue(result.findings().stream().anyMatch(finding -> "ENVIRONMENT.LIMIT".equals(finding.getRuleId())
                && FindingStatus.NOT_CHECKED.equals(finding.getStatus()) && finding.getFilePath() == null));
        assertTrue(result.findings().stream().anyMatch(finding -> "ENV-002".equals(finding.getRuleId())
                && "app0/application.properties".equals(finding.getFilePath())));
    }

    @Test
    void entryBudgetDoesNotTreatTruncatedReferencesAsDeclared() {
        var result = analyze(file("application.properties", ProjectFileType.CONFIG, distinctReferences(4_200)));

        assertTrue(hasRuleStatus(result, "ENVIRONMENT.LIMIT", FindingStatus.NOT_CHECKED));
        assertTrue(hasRuleStatus(result, "ENV-002", FindingStatus.NOT_CHECKED));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, result.fileStatuses().get("application.properties"));
    }

    @Test
    void yamlNestingAndContentLimitsCannotBeReportedAsSuccessfulParses() {
        var result = analyze(
                file("application.yaml", ProjectFileType.CONFIG, "item: " + "[".repeat(25) + "0" + "]".repeat(25)),
                file("compose.yml", ProjectFileType.COMPOSE, "#".repeat(2_001))
        );

        assertTrue(hasRuleStatus(result, "ENVIRONMENT.PARSE_ERROR", FindingStatus.NOT_CHECKED));
        assertTrue(hasRuleStatus(result, "ENVIRONMENT.LIMIT", FindingStatus.NOT_CHECKED));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, result.fileStatuses().get("application.yaml"));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, result.fileStatuses().get("compose.yml"));
    }

    @Test
    void riskyFixtureProducesExpectedRuleCoverageWithoutCredentials() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult result = analyze(
                fixture("risky/.env", ProjectFileType.CONFIG),
                fixture("risky/.env.example", ProjectFileType.CONFIG),
                fixture("risky/docker-compose.yml", ProjectFileType.COMPOSE),
                fixture("risky/application.properties", ProjectFileType.CONFIG),
                fixture("risky/application.yml", ProjectFileType.CONFIG),
                fixture("risky/Dockerfile", ProjectFileType.DOCKERFILE),
                fixture("risky/App.ts", ProjectFileType.SOURCE)
        );

        for (String rule : List.of("ENV-001", "ENV-002", "ENV-003", "ENV-004", "ENV-005", "ENV-006",
                "ENV-007", "ENV-008")) {
            assertTrue(hasRule(result, rule), "missing " + rule);
        }
        assertTrue(hasRuleStatus(result, "ENV-003", FindingStatus.FAIL));
        assertTrue(hasRuleStatus(result, "ENV-005", FindingStatus.FAIL));
        String serialized = serialized(result.findings());
        assertFalse(serialized.contains("SyntheticRiskyDbPassword!23"));
        assertFalse(serialized.contains("SyntheticRequiredMessage!23"));
    }

    @Test
    void correctedFixtureResolvesStaticProblemsWithoutForcingPass() {
        EnvironmentConfigurationService.EnvironmentAnalysisResult result = analyze(
                fixture("corrected/.env", ProjectFileType.CONFIG),
                fixture("corrected/.env.example", ProjectFileType.CONFIG),
                fixture("corrected/.env.production", ProjectFileType.CONFIG),
                fixture("corrected/config/app.env", ProjectFileType.CONFIG),
                fixture("corrected/docker-compose.yml", ProjectFileType.COMPOSE),
                fixture("corrected/application.properties", ProjectFileType.CONFIG),
                fixture("corrected/application.yml", ProjectFileType.CONFIG),
                fixture("corrected/Dockerfile", ProjectFileType.DOCKERFILE),
                fixture("corrected/App.ts", ProjectFileType.SOURCE)
        );

        assertFalse(hasRuleStatus(result, "ENV-003", FindingStatus.FAIL));
        assertFalse(hasRuleStatus(result, "ENV-005", FindingStatus.FAIL));
        assertFalse(hasRuleStatus(result, "ENV-006", FindingStatus.WARNING));
        assertFalse(hasRuleStatus(result, "ENV-008", FindingStatus.WARNING));
        assertTrue(hasRuleStatus(result, "ENV-004", FindingStatus.PASS));
        assertTrue(hasRuleStatus(result, "ENV-002", FindingStatus.WARNING));
    }

    private EnvironmentConfigurationService.EnvironmentAnalysisResult analyze(ProjectFile... files) {
        return service.analyze(new ProjectContext("TEST", "test", List.of(files)));
    }

    private static ProjectFile file(String path, ProjectFileType type, String content) {
        return new ProjectFile(path, type, content.getBytes(StandardCharsets.UTF_8).length, true, content);
    }

    private static String distinctReferences(int count) {
        StringBuilder content = new StringBuilder();
        for (int index = 0; index < count; index++) {
            content.append("app.setting").append(index).append("=${DYNAMIC_").append(index).append("}\n");
        }
        return content.toString();
    }

    private static ProjectFile fixture(String relativePath, ProjectFileType type) {
        String content;
        try {
            content = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "src/test/resources/environment-analysis", relativePath
            ));
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
        return file(relativePath, type, content);
    }

    private static boolean hasRule(EnvironmentConfigurationService.EnvironmentAnalysisResult result,
                                   String ruleId) {
        return result.findings().stream().anyMatch(finding -> ruleId.equals(finding.getRuleId()));
    }

    private static boolean hasRuleStatus(EnvironmentConfigurationService.EnvironmentAnalysisResult result,
                                         String ruleId, String status) {
        return result.findings().stream().anyMatch(finding -> ruleId.equals(finding.getRuleId())
                && status.equals(finding.getStatus()));
    }

    private static int countRules(EnvironmentConfigurationService.EnvironmentAnalysisResult result,
                                  String ruleId) {
        return (int) result.findings().stream().filter(finding -> ruleId.equals(finding.getRuleId())).count();
    }

    private static int countRules(EnvironmentConfigurationService.EnvironmentAnalysisResult result,
                                  String ruleId, String status) {
        return (int) result.findings().stream()
                .filter(finding -> ruleId.equals(finding.getRuleId()) && status.equals(finding.getStatus()))
                .count();
    }

    private static boolean hasDeclaration(EnvironmentConfigurationService.EnvironmentAnalysisResult result,
                                          String name) {
        return result.declarations().stream().anyMatch(declaration -> name.equals(declaration.name()));
    }

    private static boolean hasEmptyDeclaration(EnvironmentConfigurationService.EnvironmentAnalysisResult result,
                                               String name) {
        return result.declarations().stream().anyMatch(declaration -> name.equals(declaration.name())
                && declaration.empty() && !declaration.example());
    }

    private static boolean hasReference(EnvironmentConfigurationService.EnvironmentAnalysisResult result,
                                        String name, EnvironmentConfigurationService.RefKind kind) {
        return result.references().stream().anyMatch(reference -> name.equals(reference.name())
                && kind == reference.kind());
    }

    private static String serialized(List<Finding> findings) {
        StringBuilder result = new StringBuilder();
        for (Finding finding : findings) {
            result.append(finding.getRuleId())
                    .append(finding.getName())
                    .append(finding.getExplanation())
                    .append(finding.getSuggestedAction())
                    .append(finding.getRecommendation())
                    .append(finding.getFilePath())
                    .append(finding.getLineNumber())
                    .append(finding.getMaskedEvidence())
                    .append(finding.getServiceIdentifier())
                    .append(finding.getLimitations());
        }
        return result.toString();
    }
}
