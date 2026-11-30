package com.shipshape.backend.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SecretDetectionIntegrationTest {
    private static final List<String> PROJECT_FILES = List.of(
            "application.properties",
            ".env",
            "Dockerfile",
            "docker-compose.yml",
            ".github/workflows/deploy.yml",
            "config/app.py"
    );

    private static final List<String> PRIMARY_RULES = List.of(
            "SECRET-001", "SECRET-002", "SECRET-003", "SECRET-004",
            "SECRET-005", "SECRET-006", "SECRET-007", "SECRET-008"
    );

    private static final List<String> REGRESSION_FILES = List.of(
            "config.json",
            "app.ts",
            "Dockerfile",
            "docker-compose.yml",
            "application.example.properties",
            "fallback.properties"
    );

    private static final List<String> SYNTHETIC_VALUES = List.of(
            "SyntheticDbPassword!23",
            "AKIASYNTHETIC000000",
            "syntheticAwsSecret1234567890AbCdEfGh",
            "SyntheticApiKey1234567890",
            "ghp_SYNTHETIC000000000000000000000000000",
            "SyntheticUrlPass!23",
            "SyntheticFallback!23",
            "SyntheticDockerfileToken!23",
            "SyntheticComposePassword!23",
            "SyntheticPythonToken!23"
    );

    private static final List<String> REGRESSION_VALUES = List.of(
            "Synthetic$DbPassword!23",
            "testSyntheticPassword!23",
            "yourSyntheticApiKey!23",
            "SyntheticLegacyEnvPassword!23",
            "SyntheticBuildSecret!23",
            "SyntheticRunPassword!23",
            "AKIASYNTHETIC0000000"
    );

    @Autowired
    private MockMvc mockMvc;

    @Test
    void riskyFixtureReturnsAllSecretRulesThroughRealSpringContext() throws Exception {
        MvcResult result = mockMvc.perform(request("risky", "task-04-risky"))
                .andExpect(status().isOk())
                .andReturn();
        String body = result.getResponse().getContentAsString();

        assertTrue(hasImplementedModule(body, "SECRETS"));
        assertTrue(hasModuleStatus(body, "SECRETS", "FAIL"));
        assertTrue(body.contains("\"overallStatus\":\"FAIL\""));
        for (String rule : PRIMARY_RULES) {
            assertTrue(hasRule(body, rule));
        }
        assertTrue(hasRule(body, "DOCKER-001"));
        assertTrue(hasRulePrefix(body, "COMPOSE-"));
        for (String value : SYNTHETIC_VALUES) {
            assertFalse(body.contains(value));
        }
    }

    @Test
    void correctedFixtureReportsUnresolvedReferencesWithoutLiteralRuleFindings() throws Exception {
        MvcResult result = mockMvc.perform(request("corrected", "task-04-corrected"))
                .andExpect(status().isOk())
                .andReturn();
        String body = result.getResponse().getContentAsString();

        assertTrue(hasImplementedModule(body, "SECRETS"));
        assertTrue(hasModuleStatus(body, "SECRETS", "NOT_CHECKED"));
        assertTrue(hasRule(body, "SECRET.REFERENCE_NOT_RESOLVED"));
        for (String rule : PRIMARY_RULES) {
            assertFalse(hasRule(body, rule));
        }
        assertTrue(hasRule(body, "DOCKER-001"));
        assertTrue(hasRulePrefix(body, "COMPOSE-"));
        for (String value : SYNTHETIC_VALUES) {
            assertFalse(body.contains(value));
        }
    }

    @Test
    void regressionFixtureCoversCorrectedCasesAndRedactsCompleteResponse() throws Exception {
        MvcResult result = mockMvc.perform(request("regression", "task-04-1-regression", REGRESSION_FILES))
                .andExpect(status().isOk())
                .andReturn();
        String body = result.getResponse().getContentAsString();

        assertTrue(hasImplementedModule(body, "SECRETS"));
        assertTrue(hasModuleStatus(body, "SECRETS", "FAIL"));
        for (String rule : PRIMARY_RULES) {
            assertTrue(hasRule(body, rule));
        }
        assertFalse(hasRule(body, "SECRET.SCAN"));
        assertTrue(body.contains("BuildKit secret mounts"));
        for (String value : SYNTHETIC_VALUES) {
            assertFalse(body.contains(value));
        }
        for (String value : REGRESSION_VALUES) {
            assertFalse(body.contains(value));
        }
    }

    private MockMultipartHttpServletRequestBuilder request(String fixture, String projectName) throws Exception {
        return request(fixture, projectName, PROJECT_FILES);
    }

    private MockMultipartHttpServletRequestBuilder request(String fixture, String projectName, List<String> files) throws Exception {
        MockMultipartHttpServletRequestBuilder builder = multipart("/api/projects/analyze/files");
        for (String relativePath : files) {
            builder.file(file(fixture, relativePath));
        }
        return builder.param("projectName", projectName);
    }

    private MockMultipartFile file(String fixture, String relativePath) throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of("src/test/resources/secret-detection", fixture, relativePath));
        String fileName = Path.of(relativePath).getFileName().toString();
        return new MockMultipartFile("files", fileName, MediaType.TEXT_PLAIN_VALUE, bytes);
    }

    private boolean hasRule(String body, String ruleId) {
        return body.contains("\"ruleId\":\"" + ruleId + "\"");
    }

    private boolean hasRulePrefix(String body, String prefix) {
        return Pattern.compile("\"ruleId\":\"" + Pattern.quote(prefix) + "[^\"]*\"")
                .matcher(body)
                .find();
    }

    private boolean hasImplementedModule(String body, String module) {
        return Pattern.compile("\"implementedModules\":\\[[^\\]]*\"" + Pattern.quote(module) + "\"[^\\]]*\\]")
                .matcher(body)
                .find();
    }

    private boolean hasModuleStatus(String body, String module, String status) {
        return body.contains("\"module\":\"" + module + "\",\"status\":\"" + status + "\"");
    }
}
