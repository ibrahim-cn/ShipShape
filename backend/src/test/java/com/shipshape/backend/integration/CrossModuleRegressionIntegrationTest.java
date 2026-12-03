package com.shipshape.backend.integration;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.ProjectAnalysisResponse;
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
class CrossModuleRegressionIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void projectModulesRemainDeterministicAndRedactedWithPartialCoverage() throws Exception {
        var files = List.of(
                fixture("health-reliability/corrected", "Dockerfile"),
                fixture("health-reliability/corrected", "compose.yml"),
                fixture("health-reliability/corrected", "application-prod.properties"),
                fixture("dependency-analysis/corrected", "package.json"),
                fixture("dependency-analysis/corrected", "package-lock.json"),
                text(".gitignore", ".env\n"), text(".dockerignore", ".env\n"),
                text(".env", "APP_PASSWORD=SyntheticCrossModuleValue456\n"),
                text(".env.example", "APP_PASSWORD=\n"),
                text("malformed/compose.yml", "services: ["),
                new MockMultipartFile("files", "opaque.bin", "application/octet-stream", new byte[]{0, 0})
        );
        String response = submit(files);
        assertEquals(json.readTree(response), json.readTree(submit(files)));
        assertFalse(response.contains("SyntheticCrossModuleValue456"));
        var result = json.readValue(response, ProjectAnalysisResponse.class);
        assertTrue(result.implementedModules().containsAll(Set.of("DOCKERFILE", "COMPOSE", "SECRETS", "ENVIRONMENT",
                "IGNORE", "SPRING_CONFIG", "DEPENDENCIES", "HEALTH_RELIABILITY")));
        var expected = Set.of("DOCKERFILE", "COMPOSE", "SECRETS", "ENVIRONMENT", "IGNORE",
                "SPRING_CONFIG", "DEPENDENCIES", "HEALTH_RELIABILITY");
        var categories = result.findings().stream().map(f -> f.getCategory()).collect(Collectors.toSet());
        assertTrue(categories.containsAll(expected));
        var errors = result.findings().stream().filter(f -> FindingStatus.ERROR.equals(f.getStatus())).toList();
        assertEquals(1, errors.size());
        assertEquals("COMPOSE.PARSE_ERROR", errors.get(0).getRuleId());
        assertEquals("malformed/compose.yml", errors.get(0).getFilePath());
        assertFalse(result.coverageComplete());
        assertTrue(result.incompleteModules().containsAll(Set.of("COMPOSE", "HEALTH_RELIABILITY")));
        assertTrue(result.findings().stream().anyMatch(f -> "SECRETS".equals(f.getCategory())
                && ".env".equals(f.getFilePath()) && FindingStatus.FAIL.equals(f.getStatus())));
        var inventory = result.inventory().stream().collect(Collectors.toMap(f -> f.path(), f -> f.analysisStatus()));
        assertEquals(FileAnalysisStatus.ANALYZED, inventory.get("Dockerfile"));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, inventory.get("malformed/compose.yml"));
        assertEquals(FileAnalysisStatus.UNSUPPORTED, inventory.get("opaque.bin"));
    }

    private String submit(List<MockMultipartFile> files) throws Exception {
        var upload = multipart("/api/projects/analyze/files");
        files.forEach(upload::file);
        return mvc.perform(upload.param("projectName", "cross-module"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static MockMultipartFile fixture(String folder, String filename) throws Exception {
        return new MockMultipartFile("files", filename, "text/plain",
                Files.readAllBytes(Path.of("src/test/resources", folder, filename)));
    }

    private static MockMultipartFile text(String path, String content) {
        return new MockMultipartFile("files", path, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }
}
