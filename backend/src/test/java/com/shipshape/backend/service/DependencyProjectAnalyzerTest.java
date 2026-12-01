package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependencyProjectAnalyzerTest {
    private final DependencyProjectAnalyzer analyzer =
            new DependencyProjectAnalyzer(new DependencyAnalysisService());

    @Test
    void reportsSupportedManifestInventoryStatuses() {
        ProjectContext context = new ProjectContext("MULTIPART_FILES", "statuses", List.of(
                file("pom.xml", true, "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">"
                        + "<modelVersion>4.0.0</modelVersion><artifactId>demo</artifactId></project>"),
                file("broken/package.json", true, "{\"dependencies\":["),
                file("legacy/package-lock.json", true, "{\"lockfileVersion\":4}"),
                file("binary/pom.xml", false, ""),
                file("build.gradle", true, "dependencies { }"),
                file("README.md", true, "# demo")
        ));
        List<Finding> findings = analyzer.analyze(context);
        Map<String, FileAnalysisStatus> statuses = analyzer.analyzedFiles(context, findings).stream()
                .collect(Collectors.toMap(result -> result.path(), result -> result.status()));

        assertEquals("DEPENDENCIES", analyzer.module());
        assertEquals(FileAnalysisStatus.ANALYZED, statuses.get("pom.xml"));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, statuses.get("broken/package.json"));
        assertEquals(FileAnalysisStatus.PARSE_ERROR, statuses.get("legacy/package-lock.json"));
        assertEquals(FileAnalysisStatus.UNSUPPORTED, statuses.get("binary/pom.xml"));
        assertEquals(FileAnalysisStatus.NOT_ANALYZED, statuses.get("build.gradle"));
        assertEquals(FileAnalysisStatus.NOT_ANALYZED, statuses.get("README.md"));
        assertTrue(findings.stream().anyMatch(finding -> "DEPENDENCIES.NOT_CHECKED".equals(finding.getRuleId())
                && "build.gradle".equals(finding.getFilePath())));
        assertTrue(findings.stream().anyMatch(finding -> "DEPENDENCIES.NOT_CHECKED".equals(finding.getRuleId())
                && "binary/pom.xml".equals(finding.getFilePath())));
    }

    @Test
    void usesOnlyParsedSupportedFilesForTheFindingsStream() {
        ProjectContext context = new ProjectContext("MULTIPART_FILES", "safe", List.of(
                file("package.json", true,
                        "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"1.0.0\"}}")
        ));
        List<Finding> findings = analyzer.analyze(context);
        assertFalse(findings.isEmpty());
        assertTrue(findings.stream().allMatch(finding -> "DEPENDENCIES".equals(finding.getCategory())));
        assertTrue(findings.stream().allMatch(finding -> finding.getMaskedEvidence() == null
                || "dependency-metadata (values withheld)".equals(finding.getMaskedEvidence())));
    }

    private static ProjectFile file(String path, boolean text, String content) {
        ProjectFileType type = path.endsWith(".json") || path.endsWith(".xml") || path.endsWith(".gradle")
                ? ProjectFileType.PACKAGE_MANIFEST
                : text ? ProjectFileType.OTHER : ProjectFileType.UNSUPPORTED;
        return new ProjectFile(path, type, content.length(), text, content);
    }
}
