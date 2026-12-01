package com.shipshape.backend.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class EnvironmentAnalysisIntegrationTest {
    private static final String FIXTURE_ROOT = "src/test/resources/environment-analysis";
    private static final List<String> RISKY_FILES = List.of(
            ".env", ".env.example", "docker-compose.yml", "application.properties",
            "application.yml", "Dockerfile", "App.ts"
    );
    private static final List<String> CORRECTED_FILES = List.of(
            ".env", ".env.example", ".env.production", "config/app.env", "docker-compose.yml",
            "application.properties", "application.yml", "Dockerfile", "App.ts"
    );
    private static final List<String> PRIMARY_RULES = List.of(
            "ENV-001", "ENV-002", "ENV-003", "ENV-004", "ENV-005", "ENV-006", "ENV-007", "ENV-008"
    );
    private static final List<String> SYNTHETIC_VALUES = List.of(
            "SyntheticRiskyDbPassword!23",
            "SyntheticRiskyDefault!23",
            "SyntheticInvalidName!23",
            "SyntheticQuoted!23",
            "SyntheticExported!23",
            "SyntheticRequiredMessage!23",
            "SyntheticComposeDefault!23",
            "SyntheticDockerBuild!23",
            "SyntheticLegacy!23",
            "declared-in-worker",
            "shipshape-duplicate"
    );

    @Autowired
    private MockMvc mockMvc;

    @Test
    void riskyFixtureReturnsEnvironmentFindingsThroughRealSpringContext() throws Exception {
        String body = request("risky", "task-05-risky", RISKY_FILES);

        assertTrue(hasImplementedModule(body, "ENVIRONMENT"));
        assertTrue(hasModuleStatus(body, "ENVIRONMENT", "FAIL"));
        for (String rule : PRIMARY_RULES) {
            assertTrue(hasRule(body, rule), "missing " + rule);
        }
        assertTrue(hasImplementedModule(body, "SECRETS"));
        assertTrue(hasImplementedModule(body, "COMPOSE"));
        assertTrue(hasImplementedModule(body, "DOCKERFILE"));
        assertTrue(hasFileStatus(body, ".env", "ANALYZED"));
        assertFalse(hasRule(body, "ENVIRONMENT.LIMIT"));
        assertTrue(body.contains("\"coverageComplete\":false"));
        assertTrue(moduleInList(body, "incompleteModules", "ENVIRONMENT"));
        assertNoCredentialLiterals(body);
    }

    @Test
    void correctedFixtureResolvesStaticProblemsWithoutForcingPass() throws Exception {
        String body = request("corrected", "task-05-corrected", CORRECTED_FILES);

        assertTrue(hasImplementedModule(body, "ENVIRONMENT"));
        assertTrue(hasModuleStatus(body, "ENVIRONMENT", "WARNING"));
        assertTrue(hasModuleStatus(body, "SECRETS", "NOT_CHECKED"));
        assertTrue(body.contains("\"overallStatus\":\"WARNING\""));
        assertFalse(hasRuleStatus(body, "ENV-003", "FAIL"));
        assertFalse(hasRuleStatus(body, "ENV-005", "FAIL"));
        assertFalse(hasRuleStatus(body, "ENV-006", "WARNING"));
        assertFalse(hasRuleStatus(body, "ENV-008", "WARNING"));
        assertTrue(hasRuleStatus(body, "ENV-004", "PASS"));
        assertTrue(hasRuleStatus(body, "ENV-002", "WARNING"));
        assertTrue(hasFileStatus(body, "config/app.env", "ANALYZED"));
        assertNoCredentialLiterals(body);
    }

    @Test
    void unsupportedEnvironmentInputIsNotReportedAsPass() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "files", "notes.txt", MediaType.TEXT_PLAIN_VALUE,
                "no environment data".getBytes(StandardCharsets.UTF_8)
        );
        MvcResult result = mockMvc.perform(multipart("/api/projects/analyze/files")
                        .file(file)
                        .param("projectName", "task-05-unsupported"))
                .andExpect(status().isOk())
                .andReturn();
        String body = result.getResponse().getContentAsString();

        assertTrue(hasImplementedModule(body, "ENVIRONMENT"));
        assertTrue(hasModuleStatus(body, "ENVIRONMENT", "NOT_CHECKED"));
        assertTrue(hasRule(body, "ENVIRONMENT.NOT_CHECKED"));
        assertTrue(moduleInList(body, "notCheckedModules", "ENVIRONMENT"));
    }

    @Test
    void envFileAnalysisRejectsUnsafePathsAndNeverUsesUnuploadedFiles() throws Exception {
        String compose = """
                services:
                  api:
                    image: example/api:1.0
                    env_file:
                      - /tmp/Task5AbsoluteValueNeverEcho.env
                      - ../../Task5TraversalValueNeverEcho.env
                      - ./config/binary.env
                      - ../pom.xml
                """;
        String body = mockMvc.perform(multipart("/api/projects/analyze/files")
                        .file(textFile("deploy/compose.yml", compose))
                        .file(new MockMultipartFile("files", "deploy/config/binary.env",
                                MediaType.APPLICATION_OCTET_STREAM_VALUE, new byte[]{0, 1})))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertTrue(hasRuleStatus(body, "ENV-005", "FAIL"));
        assertTrue(hasRuleStatus(body, "ENV-005", "NOT_CHECKED"));
        assertFalse(hasRuleStatus(body, "ENV-005", "PASS"));
        assertTrue(hasFileStatus(body, "deploy/config/binary.env", "UNSUPPORTED"));
        assertTrue(moduleInList(body, "incompleteModules", "ENVIRONMENT"));
        assertFalse(body.contains("Task5AbsoluteValueNeverEcho"));
        assertFalse(body.contains("Task5TraversalValueNeverEcho"));
        assertFalse(body.contains("../pom.xml"));
    }

    @Test
    void yamlParseErrorsKeepOriginalInputOutOfFullResponse() throws Exception {
        String body = mockMvc.perform(multipart("/api/projects/analyze/files")
                        .file(textFile("application.yml", "app: [Task5MalformedValueNeverEcho\n"))
                        .file(textFile("compose.yml", "services: !task5-rejected-tag Task5TaggedValueNeverEcho\n")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertTrue(hasRuleStatus(body, "ENVIRONMENT.PARSE_ERROR", "NOT_CHECKED"));
        assertTrue(hasModuleStatus(body, "ENVIRONMENT", "NOT_CHECKED"));
        assertTrue(hasFileStatus(body, "application.yml", "PARSE_ERROR"));
        assertTrue(hasFileStatus(body, "compose.yml", "PARSE_ERROR"));
        assertTrue(moduleInList(body, "incompleteModules", "ENVIRONMENT"));
        assertFalse(body.contains("Task5MalformedValueNeverEcho"));
        assertFalse(body.contains("Task5TaggedValueNeverEcho"));
        assertFalse(body.contains("task5-rejected-tag"));
    }

    @Test
    void secretOnlyFileIsStillMarkedAnalyzed() throws Exception {
        String body = mockMvc.perform(multipart("/api/projects/analyze/files")
                        .file(textFile("settings.json", "{\"password\":\"Task5SecretValueNeverEcho!23\"}")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertTrue(hasFileStatus(body, "settings.json", "ANALYZED"));
        assertTrue(hasModuleStatus(body, "SECRETS", "FAIL"));
        assertTrue(hasModuleStatus(body, "ENVIRONMENT", "NOT_CHECKED"));
        assertFalse(body.contains("Task5SecretValueNeverEcho"));
    }

    private String request(String fixture, String projectName, List<String> files) throws Exception {
        List<MockMultipartFile> parts = new ArrayList<>();
        for (String path : files) {
            parts.add(file(fixture, path));
        }
        var builder = multipart("/api/projects/analyze/files").param("projectName", projectName);
        for (MockMultipartFile part : parts) {
            builder.file(part);
        }
        MvcResult result = mockMvc.perform(builder).andExpect(status().isOk()).andReturn();
        return result.getResponse().getContentAsString();
    }

    private static MockMultipartFile file(String fixture, String relativePath) throws Exception {
        byte[] content = Files.readAllBytes(Path.of(FIXTURE_ROOT, fixture, relativePath));
        return new MockMultipartFile("files", relativePath, MediaType.TEXT_PLAIN_VALUE, content);
    }

    private static MockMultipartFile textFile(String path, String content) {
        return new MockMultipartFile("files", path, MediaType.TEXT_PLAIN_VALUE, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertNoCredentialLiterals(String body) {
        for (String value : SYNTHETIC_VALUES) {
            assertFalse(body.contains(value), "credential literal present in response");
        }
    }

    private static boolean hasRule(String body, String ruleId) {
        return body.contains("\"ruleId\":\"" + ruleId + "\"");
    }

    private static boolean hasRuleStatus(String body, String ruleId, String status) {
        return Pattern.compile("\"ruleId\":\"" + Pattern.quote(ruleId) + "\",[^{}]*\"status\":\""
                + Pattern.quote(status) + "\"").matcher(body).find();
    }

    private static boolean hasImplementedModule(String body, String module) {
        return moduleInList(body, "implementedModules", module);
    }

    private static boolean moduleInList(String body, String field, String module) {
        int index = body.indexOf("\"" + field + "\":");
        int end = body.indexOf("]", index);
        return index >= 0 && end > index && body.substring(index, end).contains("\"" + module + "\"");
    }

    private static boolean hasModuleStatus(String body, String module, String status) {
        return body.contains("\"module\":\"" + module + "\",\"status\":\"" + status + "\"");
    }

    private static boolean hasFileStatus(String body, String path, String status) {
        return Pattern.compile("\"path\":\"" + Pattern.quote(path) + "\",[^{}]*\"analysisStatus\":\""
                + Pattern.quote(status) + "\"").matcher(body).find();
    }
}
