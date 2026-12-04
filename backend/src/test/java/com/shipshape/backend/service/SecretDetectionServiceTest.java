package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.ProjectFileType;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretDetectionServiceTest {
    private static final String PASSWORD = "SyntheticDbPassword!23";
    private static final String AWS_ID = "AKIASYNTHETIC000000";
    private static final String AWS_RAW_ID = "AKIASYNTHETIC0000000";
    private static final String AWS_SECRET = "syntheticAwsSecret1234567890AbCdEfGh";
    private static final String API_KEY = "SyntheticApiKey1234567890";
    private static final String GITHUB_TOKEN = "ghp_SYNTHETIC000000000000000000000000000";
    private static final String URL_PASSWORD = "SyntheticUrlPass!23";
    private static final String FALLBACK = "SyntheticFallback!23";
    private static final String TOKEN_FALLBACK = "SyntheticTokenFallback!23";
    private static final String DOCKERFILE_TOKEN = "SyntheticDockerfileToken!23";
    private static final String DOLLAR_PASSWORD = "Synthetic$DbPassword!23";
    private static final String TEST_PREFIX_PASSWORD = "testSyntheticPassword!23";
    private static final String YOUR_PREFIX_API_KEY = "yourSyntheticApiKey!23";
    private static final String LEGACY_ENV_PASSWORD = "SyntheticLegacyEnvPassword!23";
    private static final String BUILD_SECRET = "SyntheticBuildSecret!23";
    private static final String RUN_PASSWORD = "SyntheticRunPassword!23";

    private final SecretDetectionService service = new SecretDetectionService();

    @Test
    void treatsCheckoutPersistenceAsABooleanWithoutIgnoringCredentialAssignments() {
        var result = service.scan(".github/workflows/verify.yml", ProjectFileType.CI_CONFIG, """
                  persist-credentials: false
                  persist-credentials: SyntheticLiteralCredential123
                  DB_PASSWORD: false
                """);
        assertEquals(List.of(2, 3), result.findings().stream().map(Finding::getLineNumber).toList());
    }

    @Test
    void detectsAllEightPrimaryRulesWithReliableLineNumbers() {
        String config = """
                db.password=SyntheticDbPassword!23
                aws.access_key_id=AKIASYNTHETIC000000
                aws.secret_access_key=syntheticAwsSecret1234567890AbCdEfGh
                api.key=SyntheticApiKey1234567890
                github.token=ghp_SYNTHETIC000000000000000000000000000
                PRIVATE_KEY=-----BEGIN RSA PRIVATE KEY-----
                spring.datasource.url=jdbc:postgresql://appuser:SyntheticUrlPass!23@db:5432/appdb
                fallback.password=${DB_PASSWORD:SyntheticFallback!23}
                """;
        SecretDetectionService.ScanResult configResult = service.scan(
                "application.properties", ProjectFileType.CONFIG, config
        );

        assertEquals(Integer.valueOf(1), finding(configResult, "SECRET-001").getLineNumber());
        assertEquals(1, configResult.findings().stream()
                .filter(finding -> "SECRET-002".equals(finding.getRuleId()))
                .filter(finding -> Integer.valueOf(2).equals(finding.getLineNumber()))
                .count());
        assertEquals(1, configResult.findings().stream()
                .filter(finding -> "SECRET-002".equals(finding.getRuleId()))
                .filter(finding -> Integer.valueOf(3).equals(finding.getLineNumber()))
                .count());
        assertEquals(Integer.valueOf(4), finding(configResult, "SECRET-003").getLineNumber());
        assertEquals(Integer.valueOf(5), finding(configResult, "SECRET-004").getLineNumber());
        assertEquals(Integer.valueOf(6), finding(configResult, "SECRET-005").getLineNumber());
        assertEquals(Integer.valueOf(7), finding(configResult, "SECRET-006").getLineNumber());
        assertEquals(Integer.valueOf(8), finding(configResult, "SECRET-007").getLineNumber());

        SecretDetectionService.ScanResult dockerfileResult = service.scan(
                "Dockerfile", ProjectFileType.DOCKERFILE,
                "ENV APP_TOKEN=SyntheticDockerfileToken!23\n"
        );
        assertEquals(Integer.valueOf(1), finding(dockerfileResult, "SECRET-008").getLineNumber());
        assertEquals(FindingStatus.FAIL, finding(dockerfileResult, "SECRET-008").getStatus());
    }

    @Test
    void distinguishesReferencesPlaceholdersCommentsAndEmptyValues() {
        String content = """
                DB_PASSWORD=${DB_PASSWORD}
                api.key=${API_KEY}
                deploy.token=${{ secrets.DEPLOY_TOKEN }}
                EMPTY_PASSWORD=
                PASSWORD=changeme
                # PASSWORD=SyntheticDbPassword!23
                // API_KEY=SyntheticApiKey1234567890
                """;
        SecretDetectionService.ScanResult result = service.scan(
                "application.properties", ProjectFileType.CONFIG, content
        );

        assertTrue(result.findings().isEmpty());
        assertTrue(result.referencesSeen());
        assertFalse(ruleIds(result).contains("SECRET-001"));
        assertFalse(ruleIds(result).contains("SECRET-003"));
    }

    @Test
    void neverSerializesDetectedCredentialValues() {
        String config = """
                db.password=SyntheticDbPassword!23
                aws.access_key_id=AKIASYNTHETIC000000
                aws.secret_access_key=syntheticAwsSecret1234567890AbCdEfGh
                api.key=SyntheticApiKey1234567890
                github.token=ghp_SYNTHETIC000000000000000000000000000
                PRIVATE_KEY=-----BEGIN RSA PRIVATE KEY-----
                spring.datasource.url=jdbc:postgresql://appuser:SyntheticUrlPass!23@db:5432/appdb
                fallback.password=${DB_PASSWORD:SyntheticFallback!23}
                ENV APP_TOKEN=SyntheticDockerfileToken!23
                """;
        SecretDetectionService.ScanResult result = service.scan(
                "application.properties", ProjectFileType.CONFIG, config
        );
        String serialized = serializedFindings(result.findings());
        for (String value : List.of(PASSWORD, AWS_ID, AWS_SECRET, API_KEY, GITHUB_TOKEN,
                URL_PASSWORD, FALLBACK, DOCKERFILE_TOKEN)) {
            assertFalse(serialized.contains(value));
        }
        assertTrue(result.findings().stream().allMatch(finding ->
                finding.getMaskedEvidence().contains("value withheld")));
    }

    @Test
    void skipsUnsupportedFiles() {
        SecretDetectionService.ScanResult textResult = service.scan(
                "notes.txt", ProjectFileType.OTHER, "PASSWORD=SyntheticDbPassword!23"
        );
        SecretDetectionService.ScanResult binaryResult = service.scan(
                "image.bin", ProjectFileType.UNSUPPORTED, "PASSWORD=SyntheticDbPassword!23"
        );

        assertFalse(textResult.supported());
        assertFalse(binaryResult.supported());
        assertTrue(textResult.findings().isEmpty());
        assertTrue(binaryResult.findings().isEmpty());
    }

    @Test
    void scansMalformedStructuredTextLineByLine() {
        String content = """
                services:
                  app:
                    api_key: SyntheticApiKey1234567890
                    broken: [unclosed
                """;
        SecretDetectionService.ScanResult result = service.scan(
                "broken.yaml", ProjectFileType.CONFIG, content
        );

        assertEquals(Integer.valueOf(3), finding(result, "SECRET-003").getLineNumber());
    }

    @Test
    void boundsVeryLongLinesAndReportsTruncation() {
        String content = "PASSWORD=" + "a".repeat(3000) + "SyntheticDbPassword!23\n";
        SecretDetectionService.ScanResult result = service.scan(
                "application.properties", ProjectFileType.CONFIG, content
        );

        assertTrue(result.truncated());
        assertTrue(ruleIds(result).contains("SECRET-001"));
        assertFalse(serializedFindings(result.findings()).contains(PASSWORD));
    }

    @Test
    void avoidsDuplicateComposeEnvironmentAssignments() {
        String compose = """
                services:
                  app:
                    image: registry.example.com/app:1.0
                    environment:
                      DB_PASSWORD: SyntheticComposePassword!23
                """;
        SecretDetectionService.ScanResult result = service.scan(
                "compose.yaml", ProjectFileType.COMPOSE, compose
        );

        assertFalse(ruleIds(result).contains("SECRET-001"));
        assertFalse(ruleIds(result).contains("SECRET-002"));
        assertFalse(ruleIds(result).contains("SECRET-003"));
    }

    @Test
    void detectsQuotedKeysInJsonYamlAndJavaScriptObjects() {
        String json = """
                {"db.password":"%s","api.key":"%s"}
                """.formatted(PASSWORD, API_KEY);
        SecretDetectionService.ScanResult jsonResult = service.scan(
                "config.json", ProjectFileType.CONFIG, json
        );

        String yaml = """
                service:
                  "db.password": "%s"
                """.formatted(PASSWORD);
        SecretDetectionService.ScanResult yamlResult = service.scan(
                "config.yaml", ProjectFileType.CONFIG, yaml
        );

        String script = """
                const config = { "api.key": "%s", 'password': '%s' };
                """.formatted(API_KEY, PASSWORD);
        SecretDetectionService.ScanResult scriptResult = service.scan(
                "app.ts", ProjectFileType.SOURCE, script
        );

        assertTrue(ruleIds(jsonResult).contains("SECRET-001"));
        assertTrue(ruleIds(jsonResult).contains("SECRET-003"));
        assertTrue(ruleIds(yamlResult).contains("SECRET-001"));
        assertTrue(ruleIds(scriptResult).contains("SECRET-001"));
        assertTrue(ruleIds(scriptResult).contains("SECRET-003"));
    }

    @Test
    void detectsEveryAssignmentOnOneLineIncludingNonSensitivePrefix() {
        String json = """
                {"mode":"readonly","db.password":"%s","api.key":"%s"}
                """.formatted(PASSWORD, API_KEY);
        SecretDetectionService.ScanResult jsonResult = service.scan(
                "config.json", ProjectFileType.CONFIG, json
        );

        String values = "mode=readonly DB_PASSWORD=" + PASSWORD + " API_TOKEN=" + API_KEY;
        SecretDetectionService.ScanResult propertyResult = service.scan(
                "application.properties", ProjectFileType.CONFIG, values
        );

        assertTrue(ruleIds(jsonResult).contains("SECRET-001"));
        assertTrue(ruleIds(jsonResult).contains("SECRET-003"));
        assertTrue(ruleIds(propertyResult).contains("SECRET-001"));
        assertTrue(ruleIds(propertyResult).contains("SECRET-003"));
    }

    @Test
    void treatsDollarSignInLiteralPasswordAsCredential() {
        SecretDetectionService.ScanResult result = service.scan(
                "application.properties", ProjectFileType.CONFIG,
                "DB_PASSWORD=" + DOLLAR_PASSWORD + "\n"
        );

        assertTrue(ruleIds(result).contains("SECRET-001"));
        assertFalse(result.referencesSeen());
    }

    @Test
    void keepsMisleadingPlaceholderPrefixesAsLiteralInProductionFiles() {
        SecretDetectionService.ScanResult production = service.scan(
                "application.properties", ProjectFileType.CONFIG,
                "testPassword=" + TEST_PREFIX_PASSWORD + "\nyourApiKey=" + YOUR_PREFIX_API_KEY + "\n"
        );
        SecretDetectionService.ScanResult example = service.scan(
                "application.example.properties", ProjectFileType.CONFIG,
                "PASSWORD=your-password-here\nAPI_KEY=test-api-key-here\n"
        );

        assertTrue(ruleIds(production).contains("SECRET-001"));
        assertTrue(ruleIds(production).contains("SECRET-003"));
        assertTrue(example.findings().isEmpty());
    }

    @Test
    void detectsLegacyDockerfileEnvArgAndRunAssignments() {
        String dockerfile = """
                FROM node:20-alpine
                ENV DB_PASSWORD %s API_TOKEN=%s
                ARG BUILD_SECRET=%s
                RUN echo PASSWORD=%s
                """.formatted(LEGACY_ENV_PASSWORD, API_KEY, BUILD_SECRET, RUN_PASSWORD);
        SecretDetectionService.ScanResult result = service.scan(
                "Dockerfile", ProjectFileType.DOCKERFILE, dockerfile
        );

        List<Integer> lines = lineNumbers(result, "SECRET-008");
        assertEquals(4, lines.size());
        assertTrue(lines.contains(2));
        assertTrue(lines.contains(3));
        assertTrue(lines.contains(4));
        assertTrue(result.findings().stream()
                .filter(finding -> "SECRET-008".equals(finding.getRuleId()))
                .allMatch(finding -> finding.getSuggestedAction().contains("BuildKit secret mounts")));
    }

    @Test
    void treatsMixedLiteralReferenceConnectionCredentialsAsUnresolved() {
        SecretDetectionService.ScanResult result = service.scan(
                "application.properties", ProjectFileType.CONFIG,
                "URL=jdbc:postgresql://appuser:prefix$DB_PASSWORD@db:5432/appdb\n"
        );

        assertFalse(ruleIds(result).contains("SECRET-006"));
        assertTrue(result.referencesSeen());
    }

    @Test
    void preservesRecognizablePatternsInComposeAndOnlyDeduplicatesAssignments() {
        String compose = """
                services:
                  app:
                    image: registry.example.com/app:1.0
                    environment:
                      DB_PASSWORD: SyntheticComposePassword!23
                    build:
                      args:
                        GITHUB_TOKEN: %s
                        AWS_ACCESS_KEY_ID: %s
                        PRIVATE_KEY: %s
                        DATABASE_URL: jdbc:postgresql://appuser:%s@db:5432/appdb
                    command: echo ${DEPLOY_PASSWORD:%s}
                """.formatted(GITHUB_TOKEN, AWS_RAW_ID, "-----BEGIN RSA PRIVATE KEY-----",
                URL_PASSWORD, FALLBACK);
        SecretDetectionService.ScanResult result = service.scan(
                "compose.yaml", ProjectFileType.COMPOSE, compose
        );

        assertFalse(ruleIds(result).contains("SECRET-001"));
        assertTrue(ruleIds(result).contains("SECRET-002"));
        assertTrue(ruleIds(result).contains("SECRET-004"));
        assertTrue(ruleIds(result).contains("SECRET-005"));
        assertTrue(ruleIds(result).contains("SECRET-006"));
        assertTrue(ruleIds(result).contains("SECRET-007"));
    }

    @Test
    void detectsMultipleSensitiveExpressionsOnOneLine() {
        SecretDetectionService.ScanResult result = service.scan(
                "application.properties", ProjectFileType.CONFIG,
                "DB_PASSWORD=${DB_PASSWORD:%s} API_TOKEN=${API_TOKEN:%s}\n"
                        .formatted(FALLBACK, TOKEN_FALLBACK)
        );

        assertEquals(2, lineNumbers(result, "SECRET-007").size());
        assertTrue(result.referencesSeen());
    }

    @Test
    void reportsFindingLimitAndKeepsEarlierFindings() {
        String content = "PASSWORD=SyntheticLimitPassword!23\n".repeat(45);
        SecretDetectionService.ScanResult result = service.scan(
                "application.properties", ProjectFileType.CONFIG, content
        );

        assertTrue(result.findingLimitReached());
        assertFalse(result.truncated());
        assertEquals(40, result.findings().size());
    }

    private String serializedFindings(List<Finding> findings) {
        StringBuilder serialized = new StringBuilder();
        for (Finding finding : findings) {
            serialized.append(finding.getRuleId())
                    .append(finding.getCategory())
                    .append(finding.getName())
                    .append(finding.getStatus())
                    .append(finding.getSeverity())
                    .append(finding.getExplanation())
                    .append(finding.getSuggestedAction())
                    .append(finding.getRecommendation())
                    .append(finding.getFilePath())
                    .append(finding.getLineNumber())
                    .append(finding.getMaskedEvidence())
                    .append(finding.getServiceIdentifier())
                    .append(finding.getLimitations());
        }
        return serialized.toString();
    }

    private Finding finding(SecretDetectionService.ScanResult result, String ruleId) {
        return result.findings().stream()
                .filter(finding -> ruleId.equals(finding.getRuleId()))
                .findFirst()
                .orElseThrow();
    }

    private Set<String> ruleIds(SecretDetectionService.ScanResult result) {
        Set<String> ids = new HashSet<>();
        for (Finding finding : result.findings()) {
            ids.add(finding.getRuleId());
        }
        return ids;
    }

    private List<Integer> lineNumbers(SecretDetectionService.ScanResult result, String ruleId) {
        return result.findings().stream()
                .filter(finding -> ruleId.equals(finding.getRuleId()))
                .map(Finding::getLineNumber)
                .toList();
    }
}
