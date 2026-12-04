package com.shipshape.backend.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import static com.shipshape.backend.service.ProjectArchiveReaderTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ProjectArchiveIntegrationTest {
    @Autowired MockMvc mvc;

    @Test
    void archiveUsesTheExistingAnalysisInventoryAndCoverage() throws Exception {
        var archive = part(zip(entry("Dock/Dockerfile", "FROM node:20\nCMD [\"node\"]")));
        String json = mvc.perform(multipart("/api/projects/analyze/zip").file(archive))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var result = JsonMapper.builder().build().readTree(json);
        assertEquals("ZIP_ARCHIVE", result.path("source").asString());
        assertEquals("Dock/Dockerfile", result.path("inventory").get(0).path("path").asString());
        assertEquals("ANALYZED", result.path("inventory").get(0).path("analysisStatus").asString());
        assertFalse(result.path("coverageComplete").asBoolean());
    }

    @Test
    void rejectsMultipleArchiveParts() throws Exception {
        var archive = part(zip(entry("fixture.txt", "text")));
        mvc.perform(multipart("/api/projects/analyze/zip").file(archive).file(archive)).andExpect(status().isBadRequest());
    }
}
