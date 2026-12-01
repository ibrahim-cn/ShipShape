package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpringConfigurationAnalysisServiceTest {
    private final ProjectInputService input = new ProjectInputService();
    private final SpringConfigurationAnalysisService service = new SpringConfigurationAnalysisService();

    @Test
    void developmentAndTestSettingsDoNotEstablishProductionCoverage() {
        List<Finding> findings = analyze("app/application.properties", "spring.profiles.active=dev\n",
                "app/application-dev.yml", "debug: true\n",
                "app/src/test/resources/application-prod.yaml", "spring.jpa.hibernate.ddl-auto: create\n");
        assertTrue(has(findings, "SPRING-001", "NOT_CHECKED", "app/application.properties"));
        assertFalse(findings.stream().anyMatch(finding -> Set.of("PASS", "WARNING", "FAIL").contains(finding.getStatus())));
    }

    @Test
    void profilePropertiesOverrideBaseWithoutBorrowingSettingsFromOtherDirectories() {
        List<Finding> findings = analyze("alpha/application.properties", "spring.jpa.hibernate.ddl-auto=create\n",
                "alpha/application-prod.properties", "spring.jpa.hibernate.ddl-auto=validate\n",
                "beta/application-prod.properties", "debug=false\n");
        assertTrue(has(findings, "SPRING-006", "PASS", "alpha/application-prod.properties"));
        assertTrue(has(findings, "SPRING-006", "NOT_CHECKED", "beta/application-prod.properties"));
        assertFalse(findings.stream().anyMatch(finding -> "SPRING-006".equals(finding.getRuleId()) && "FAIL".equals(finding.getStatus())));
    }

    @Test
    void laterApplicableYamlDocumentsOverrideEarlierOnesButOtherProfilesDoNot() {
        List<Finding> findings = analyze("application.yaml", """
                server.error.include-stacktrace: always
                debug: true
                ---
                spring.config.activate.on-profile: prod
                debug: false
                server.error.include-stacktrace: never
                ---
                spring.profiles: dev
                debug: true
                """);
        assertTrue(has(findings, "SPRING-001", "PASS", "application.yaml"));
        assertEquals(5, find(findings, "SPRING-005", "PASS", "application.yaml").getLineNumber());
        assertTrue(has(findings, "SPRING-004", "PASS", "application.yaml"));
        assertFalse(findings.stream().anyMatch(finding -> "WARNING".equals(finding.getStatus())));
    }

    @Test
    void evaluatesProdAndProductionCandidatesIndependently() {
        List<Finding> findings = analyze("application-prod.yaml", "spring.h2.console.enabled: true\n",
                "application-production.yml", "spring.h2.console.enabled: false\n");
        assertTrue(has(findings, "SPRING-003", "WARNING", "application-prod.yaml"));
        assertTrue(has(findings, "SPRING-003", "PASS", "application-production.yml"));
    }

    @Test
    void conflictingSameRankValuesStayUncheckedUnlessAnApplicableProfileOverridesThem() {
        List<Finding> ambiguous = analyze("application.properties", "spring.profiles.active=prod\ndebug=false\n",
                "application.yml", "debug: true\n");
        assertTrue(ambiguous.stream().anyMatch(finding -> "SPRING-005".equals(finding.getRuleId()) && "NOT_CHECKED".equals(finding.getStatus())));
        assertFalse(ambiguous.stream().anyMatch(finding -> "SPRING-005".equals(finding.getRuleId()) && "PASS".equals(finding.getStatus())));
        List<Finding> overridden = analyze("application.properties", "debug=false\n", "application.yml", "debug: true\n",
                "application-prod.yml", "debug: false\n");
        assertTrue(has(overridden, "SPRING-005", "PASS", "application-prod.yml"));
    }

    @Test
    void invalidActivatedProfileAndRelevantImportsBlockEffectiveDecisions() {
        for (String configuration : List.of("spring.config.activate.on-profile: prod | cloud\ndebug: false\n",
                "spring.config.import: optional:classpath:extra.yml\ndebug: false\n",
                "spring.config.import.location: optional:classpath:extra.yml\ndebug: false\n",
                "spring.profiles.group.prod: [database, logging]\ndebug: false\n",
                "spring.config.activate.on-cloud-platform: kubernetes\ndebug: false\n")) {
            List<Finding> findings = analyze("application-prod.yml", configuration);
            assertEquals(7, findings.stream().filter(finding -> "NOT_CHECKED".equals(finding.getStatus())).count());
        }
    }

    @Test
    void developmentImportsDoNotBlockLiteralProductionSettings() {
        List<Finding> findings = analyze("application.yml", """
                debug: true
                ---
                spring.config.activate.on-profile: dev
                spring.config.import: optional:classpath:never-loaded.yml
                """, "application-prod.properties", "debug=false\n");
        assertTrue(has(findings, "SPRING-001", "PASS", "application-prod.properties"));
        assertTrue(has(findings, "SPRING-005", "PASS", "application-prod.properties"));
    }

    @Test
    void flagsActuatorWildcardUnlessWebExposureIsExplicitlyDisabled() {
        String wildcard = "management.endpoints.web.exposure.include=*\n";
        assertTrue(has(analyze("application-prod.properties", wildcard), "SPRING-002", "WARNING", "application-prod.properties"));
        for (String disabling : List.of("management.endpoints.web.exposure.exclude=*\n", "management.server.port=-1\n",
                "management.endpoints.access.max-permitted=none\n")) {
            assertTrue(has(analyze("application-prod.properties", wildcard + disabling), "SPRING-002", "PASS", "application-prod.properties"));
        }
    }

    @Test
    void respectsActuatorExclusionsAndSupportedEndpointControls() {
        String include = "management.endpoints.web.exposure.include=health,env,configprops,heapdump\n";
        List<Finding> findings = analyze("application-prod.properties", include
                + "management.endpoints.web.exposure.exclude=env\nmanagement.endpoint.configprops.access=none\n"
                + "management.endpoint.heapdump.enabled=false\n");
        assertTrue(has(findings, "SPRING-002", "PASS", "application-prod.properties"));
        List<Finding> enabled = analyze("application-prod.properties", include
                + "management.endpoints.enabled-by-default=false\nmanagement.endpoint.env.enabled=true\n");
        assertTrue(has(enabled, "SPRING-002", "WARNING", "application-prod.properties"));
    }

    @Test
    void retainsActuatorWarningAndIncompleteCoverageForDifferentEndpoints() {
        List<Finding> findings = analyze("application-prod.properties", """
                management.endpoints.web.exposure.include=env,loggers
                management.endpoint.env.access=${ENDPOINT_ACCESS}
                """);
        assertTrue(has(findings, "SPRING-002", "WARNING", "application-prod.properties"));
        assertEquals(2, find(findings, "SPRING-002", "NOT_CHECKED", "application-prod.properties").getLineNumber());
    }

    @Test
    void flagsDevelopmentErrorLoggingSchemaAndCookieSettings() {
        List<Finding> findings = analyze("application-prod.properties", """
                spring.h2.console.enabled=yes
                server.error.include-message=on_param
                spring.web.error.include-stacktrace=always
                logging.level.ROOT=TRACE
                spring.jpa.show-sql=true
                spring.jpa.hibernate.ddl-auto=update
                server.servlet.session.cookie.httpOnly=false
                server.servlet.session.cookie.secure=off
                """);
        for (String rule : List.of("SPRING-003", "SPRING-004", "SPRING-005", "SPRING-006", "SPRING-007")) {
            assertTrue(has(findings, rule, "WARNING", "application-prod.properties"), rule);
        }
        for (String rule : List.of("SPRING-004", "SPRING-007")) {
            assertEquals(2, findings.stream().filter(finding -> rule.equals(finding.getRuleId())
                    && "WARNING".equals(finding.getStatus())).count(), rule);
        }
    }

    @Test
    void warnsOnUpdateAndFailsDestructiveDdlModesWithoutReturningTheMode() {
        for (String mode : List.of("create", "create-drop")) {
            var finding = find(analyze("application-prod.properties", "spring.jpa.hibernate.ddl-auto=" + mode + "\n"),
                    "SPRING-006", "FAIL", "application-prod.properties");
            assertFalse(finding.getExplanation().contains(mode));
            assertEquals(1, finding.getLineNumber());
        }
        assertTrue(has(analyze("application-prod.properties", "spring.jpa.hibernate.ddl-auto=update\n"),
                "SPRING-006", "WARNING", "application-prod.properties"));
    }

    @Test
    void conflictingSchemaAndErrorAliasesStayUnchecked() {
        List<Finding> findings = analyze("application-prod.properties", """
                server.error.include-stacktrace=always
                spring.web.error.include-stacktrace=never
                spring.jpa.hibernate.ddl-auto=validate
                spring.jpa.properties.hibernate.hbm2ddl.auto=create-drop
                """);
        assertEquals(2, find(findings, "SPRING-004", "NOT_CHECKED", "application-prod.properties").getLineNumber());
        assertEquals(4, find(findings, "SPRING-006", "NOT_CHECKED", "application-prod.properties").getLineNumber());
        assertFalse(findings.stream().anyMatch(finding -> Set.of("WARNING", "FAIL").contains(finding.getStatus())));
    }

    @Test
    void unresolvedAncestorAndIndexedSettingsDoNotProduceFalsePasses() {
        List<Finding> findings = analyze("application.properties", "server.servlet.session.cookie.secure=true\n",
                "application-prod.properties", "server.servlet.session.cookie=${COOKIE_SETTINGS}\n"
                        + "management.endpoints.web.exposure.include[0]=health\n");
        assertTrue(has(findings, "SPRING-007", "NOT_CHECKED", "application-prod.properties"));
        assertTrue(has(findings, "SPRING-002", "NOT_CHECKED", "application-prod.properties"));
        assertFalse(has(findings, "SPRING-007", "PASS", "application.properties"));
    }

    @Test
    void doesNotResolvePlaceholdersOrReturnDefaultsAndUnrecognizedValues() {
        List<Finding> findings = analyze("application-prod.properties", """
                spring.h2.console.enabled=${HOST_VALUE:SyntheticValueNeverEcho}
                server.error.include-message=UnrecognizedSettingNeverEcho
                """);
        assertTrue(has(findings, "SPRING-003", "NOT_CHECKED", "application-prod.properties"));
        assertTrue(has(findings, "SPRING-004", "NOT_CHECKED", "application-prod.properties"));
        for (Finding finding : findings) {
            assertFalse((finding.getExplanation() + finding.getRecommendation() + finding.getMaskedEvidence()).contains("NeverEcho"));
        }
    }

    @Test
    void malformedDevelopmentInputDoesNotContributeSettingsToProduction() {
        List<Finding> findings = analyze("application-dev.yaml", "debug: [\n", "application-prod.properties", "debug=false\n");
        assertTrue(has(findings, "SPRING_CONFIG.PARSE_ERROR", "NOT_CHECKED", "application-dev.yaml"));
        assertTrue(has(findings, "SPRING-005", "PASS", "application-prod.properties"));
    }

    @Test
    void requestDocumentAndFindingLimitsReportIncompleteCoverage() {
        List<MultipartFile> settings = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            settings.add(file("settings-" + index + "/application-prod.properties", "debug=false\n".repeat(1_500)));
        }
        List<Finding> limitedSettings = service.analyze(input.buildContext(settings, "setting-limit"));
        assertTrue(has(limitedSettings, "SPRING_CONFIG.LIMIT", "NOT_CHECKED", "settings-4/application-prod.properties"));

        List<MultipartFile> documents = new ArrayList<>();
        for (int index = 0; index < 9; index++) {
            documents.add(file("app-" + index + "/application-prod.yml", "---\ndebug: false\n".repeat(16)));
        }
        List<Finding> limitedDocuments = service.analyze(input.buildContext(documents, "document-limit"));
        assertTrue(has(limitedDocuments, "SPRING_CONFIG.LIMIT", "NOT_CHECKED", "app-8/application-prod.yml"));
        assertFalse(has(limitedDocuments, "SPRING-005", "PASS", "app-8/application-prod.yml"));

        List<MultipartFile> scopes = new ArrayList<>();
        for (int index = 0; index < 40; index++) {
            scopes.add(file("app-" + index + "/application-prod.properties", "debug=false\n"));
        }
        List<Finding> limitedFindings = service.analyze(input.buildContext(scopes, "finding-limit"));
        assertEquals(240, limitedFindings.size());
        assertTrue(has(limitedFindings, "SPRING_CONFIG.LIMIT", "NOT_CHECKED", null));
    }

    private List<Finding> analyze(String... pairs) {
        List<MultipartFile> files = new ArrayList<>();
        for (int index = 0; index < pairs.length; index += 2) {
            files.add(file(pairs[index], pairs[index + 1]));
        }
        return service.analyze(input.buildContext(files, "spring-scope"));
    }

    private static MockMultipartFile file(String path, String text) {
        return new MockMultipartFile("files", path, "text/plain", text.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean has(List<Finding> findings, String rule, String status, String path) {
        return findings.stream().anyMatch(finding -> matches(finding, rule, status, path));
    }

    private static Finding find(List<Finding> findings, String rule, String status, String path) {
        return findings.stream().filter(finding -> matches(finding, rule, status, path)).findFirst().orElseThrow();
    }

    private static boolean matches(Finding finding, String rule, String status, String path) {
        return rule.equals(finding.getRuleId()) && status.equals(finding.getStatus()) && Objects.equals(path, finding.getFilePath());
    }
}
