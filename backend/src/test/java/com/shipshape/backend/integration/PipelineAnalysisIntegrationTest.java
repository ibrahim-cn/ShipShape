package com.shipshape.backend.integration;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.ProjectAnalysisResponse;
import com.shipshape.backend.dto.ProjectFileType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class PipelineAnalysisIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void multipartRecordsPipelineFindingsInventoryAndRedaction() throws Exception {
        var request = multipart("/api/projects/analyze/files")
                .file(fixture(".github/workflows/deploy.yaml", "risky.yml"))
                .file(fixture(".gitlab-ci.yml", "gitlab.yml"))
                .file(new MockMultipartFile("files", ".github/workflows/bad.yml", "text/plain", "jobs: [".getBytes()));
        String response = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(response.contains("SyntheticPipelineLiteral987"));
        assertFalse(response.contains("github.event.pull_request.title"));
        var result = json.readValue(response, ProjectAnalysisResponse.class);
        assertTrue(result.implementedModules().contains("CI_CD"));
        assertTrue(result.incompleteModules().contains("CI_CD"));
        assertEquals("FAIL", result.modules().stream().filter(m -> m.module().equals("CI_CD")).findFirst().orElseThrow().status());
        assertEquals(ProjectFileType.CI_CONFIG, result.inventory().get(1).type());
        assertEquals(FileAnalysisStatus.PARSE_ERROR, result.inventory().get(2).analysisStatus());
        assertTrue(result.findings().stream().anyMatch(f -> "CICD-003".equals(f.getRuleId()) && f.getLineNumber() == 11));
    }

    private static MockMultipartFile fixture(String path, String name) throws Exception {
        return new MockMultipartFile("files", path, "text/plain", Files.readAllBytes(Path.of("src/test/resources/pipeline-analysis", name)));
    }
}
