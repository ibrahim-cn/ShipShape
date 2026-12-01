package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectContext;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependencyAnalysisServiceTest {
    private static final Set<String> RULES = Set.of(
            "DEP-001", "DEP-002", "DEP-003", "DEP-004", "DEP-005", "DEP-006", "DEP-007", "DEP-008"
    );
    private static final String CORRECTED_POM = """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>com.example</groupId>
              <artifactId>corrected-app</artifactId>
              <version>1.0.0</version>
              <properties><lib.version>2.3.4</lib.version></properties>
              <dependencyManagement><dependencies>
                <dependency><groupId>com.example</groupId><artifactId>managed-lib</artifactId><version>3.2.1</version></dependency>
              </dependencies></dependencyManagement>
              <dependencies>
                <dependency><groupId>com.example</groupId><artifactId>fixed-lib</artifactId><version>1.0.0</version></dependency>
                <dependency><groupId>com.example</groupId><artifactId>property-lib</artifactId><version>${lib.version}</version></dependency>
                <dependency><groupId>com.example</groupId><artifactId>managed-lib</artifactId></dependency>
              </dependencies>
            </project>
            """;
    private static final String CORRECTED_PACKAGE = """
            {"name":"corrected-app","version":"1.0.0","private":true,
             "dependencies":{"alpha":"^1.2.0","beta":"~2.1.0","gamma":"3.0.0"},
             "devDependencies":{"delta":"^4.0.0"}}
            """;
    private static final String CORRECTED_LOCK = """
            {"name":"corrected-app","version":"1.0.0","lockfileVersion":3,"requires":true,
             "packages":{
               "":{"name":"corrected-app","version":"1.0.0",
                    "dependencies":{"alpha":"^1.2.0","beta":"~2.1.0","gamma":"3.0.0"},
                    "devDependencies":{"delta":"^4.0.0"}},
               "node_modules/alpha":{"version":"1.9.0"},
               "node_modules/beta":{"version":"2.1.4"},
               "node_modules/gamma":{"version":"3.0.0"},
               "node_modules/delta":{"version":"4.2.0","dev":true}
             }}
            """;

    private final ProjectInputService input = new ProjectInputService();
    private final DependencyAnalysisService service = new DependencyAnalysisService();

    @Test
    void correctedMavenAndNpmProjectPassesAllEightRules() {
        List<Finding> findings = analyze(
                "pom.xml", CORRECTED_POM,
                "package.json", CORRECTED_PACKAGE,
                "package-lock.json", CORRECTED_LOCK
        );

        assertEquals(RULES, ruleIds(findings));
        assertTrue(findings.stream().allMatch(finding -> "PASS".equals(finding.getStatus())),
                () -> findings.stream().filter(finding -> !"PASS".equals(finding.getStatus()))
                        .map(finding -> finding.getRuleId() + " " + finding.getStatus() + " " + finding.getExplanation())
                        .toList().toString());
        assertEquals("PASS", category(findings, "DEP-005").getStatus());
        assertEquals("PASS", category(findings, "DEP-007").getStatus());
        assertEquals("PASS", category(findings, "DEP-004").getStatus());
    }

    @Test
    void riskyMavenVersionsAndConflictsAreReportedWithoutReturningValues() {
        List<Finding> findings = analyze("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>risky-app</artifactId>
                  <version>1.0.0</version>
                  <dependencies>
                    <dependency><groupId>com.example</groupId><artifactId>snapshot-lib</artifactId>
                      <version>2.0.0-SNAPSHOT</version></dependency>
                    <dependency><groupId>com.example</groupId><artifactId>dynamic-lib</artifactId>
                      <version>[1.0,2.0)</version></dependency>
                    <dependency><groupId>com.example</groupId><artifactId>missing-lib</artifactId></dependency>
                    <dependency><groupId>com.example</groupId><artifactId>duplicate-lib</artifactId>
                      <version>1.0.0</version></dependency>
                    <dependency><groupId>com.example</groupId><artifactId>duplicate-lib</artifactId>
                      <version>2.0.0</version></dependency>
                  </dependencies>
                </project>
                """);

        assertTrue(has(findings, "DEP-005", "WARNING", "pom.xml"));
        assertTrue(has(findings, "DEP-006", "WARNING", "pom.xml"));
        assertTrue(has(findings, "DEP-007", "FAIL", "pom.xml"));
        assertTrue(has(findings, "DEP-008", "FAIL", "pom.xml"));
        assertTrue(findings.stream().filter(finding -> Set.of("WARNING", "FAIL").contains(finding.getStatus()))
                .allMatch(finding -> finding.getLineNumber() != null && finding.getLineNumber() > 0));
        assertRedacted(findings, "2.0.0-SNAPSHOT", "[1.0,2.0)", "duplicate-lib", "missing-lib");
    }

    @Test
    void mavenLocalManagementAndPropertyResolutionAvoidFalseFailures() {
        List<Finding> findings = analyze("pom.xml", CORRECTED_POM);
        assertEquals(Set.of("DEP-001", "DEP-005", "DEP-006", "DEP-007", "DEP-008"), ruleIds(findings));
        assertEquals("PASS", category(findings, "DEP-007").getStatus());
        assertEquals("PASS", category(findings, "DEP-005").getStatus());
        assertEquals("PASS", category(findings, "DEP-006").getStatus());
    }

    @Test
    void parentBomAndProfileManagedVersionsRemainNotChecked() {
        var parent = analyze("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <parent><groupId>com.example</groupId><artifactId>parent</artifactId><version>1.0.0</version></parent>
                  <artifactId>child</artifactId>
                  <dependencies><dependency><groupId>com.example</groupId><artifactId>library</artifactId></dependency></dependencies>
                </project>
                """);
        assertTrue(has(parent, "DEP-007", "NOT_CHECKED", "pom.xml"));
        assertTrue(has(parent, "DEP-005", "NOT_CHECKED", "pom.xml"));
        assertTrue(has(parent, "DEP-006", "NOT_CHECKED", "pom.xml"));

        var bom = analyze("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <artifactId>child</artifactId>
                  <dependencyManagement><dependencies><dependency>
                    <groupId>com.example</groupId><artifactId>bom</artifactId><version>1.0.0</version>
                    <type>pom</type><scope>import</scope>
                  </dependency></dependencies></dependencyManagement>
                  <dependencies><dependency><groupId>com.example</groupId><artifactId>library</artifactId></dependency></dependencies>
                </project>
                """);
        assertTrue(has(bom, "DEP-007", "NOT_CHECKED", "pom.xml"));

        var profiles = analyze("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <artifactId>child</artifactId>
                  <dependencies><dependency><groupId>com.example</groupId><artifactId>library</artifactId>
                    <version>1.0.0</version></dependency></dependencies>
                  <profiles><profile><id>prod</id><dependencies><dependency>
                    <groupId>com.example</groupId><artifactId>profile-lib</artifactId><version>2.0.0</version>
                  </dependency></dependencies></profile></profiles>
                </project>
                """);
        for (String rule : List.of("DEP-005", "DEP-006", "DEP-007", "DEP-008")) {
            assertTrue(has(profiles, rule, "NOT_CHECKED", "pom.xml"), rule);
        }

        var incompleteBom = analyze("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <artifactId>child</artifactId>
                  <dependencyManagement><dependencies><dependency>
                    <groupId>com.example</groupId><artifactId>bom</artifactId><version>1.0.0</version>
                    <scope>import</scope>
                  </dependency></dependencies></dependencyManagement>
                  <dependencies><dependency><groupId>com.example</groupId><artifactId>library</artifactId></dependency></dependencies>
                </project>
                """);
        assertTrue(has(incompleteBom, "DEP-007", "NOT_CHECKED", "pom.xml"));
    }

    @Test
    void unresolvedMavenPropertiesAndCyclesStayNotChecked() {
        var unresolved = analyze("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <artifactId>child</artifactId>
                  <dependencies><dependency><groupId>com.example</groupId><artifactId>library</artifactId>
                    <version>${missing.version}</version></dependency></dependencies>
                </project>
                """);
        assertTrue(has(unresolved, "DEP-007", "NOT_CHECKED", "pom.xml"));
        assertTrue(has(unresolved, "DEP-005", "NOT_CHECKED", "pom.xml"));
        assertTrue(has(unresolved, "DEP-006", "NOT_CHECKED", "pom.xml"));

        var cycle = analyze("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <artifactId>child</artifactId>
                  <properties><a>${b}</a><b>${a}</b></properties>
                  <dependencies><dependency><groupId>com.example</groupId><artifactId>library</artifactId>
                    <version>${a}</version></dependency></dependencies>
                </project>
                """);
        assertTrue(has(cycle, "DEP-007", "NOT_CHECKED", "pom.xml"));

        var environment = analyze("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <artifactId>child</artifactId>
                  <dependencies><dependency><groupId>com.example</groupId><artifactId>library</artifactId>
                    <version>${env.HOST_VERSION}</version></dependency></dependencies>
                </project>
                """);
        assertTrue(has(environment, "DEP-007", "NOT_CHECKED", "pom.xml"));
    }

    @Test
    void npmMissingLockfileWarnsForDependenciesAndDoesNotFlagRangesWhenLockIsConsistent() {
        var missing = analyze("package.json", """
                {"name":"demo","version":"1.0.0","dependencies":{"alpha":"^1.0.0"}}
                """);
        assertTrue(has(missing, "DEP-002", "WARNING", "package.json"));
        assertTrue(has(missing, "DEP-003", "NOT_CHECKED", "package.json"));
        assertTrue(has(missing, "DEP-004", "WARNING", "package.json"));

        var pinned = analyze("package.json", """
                {"name":"demo","version":"1.0.0","dependencies":{"alpha":"1.0.0"}}
                """);
        assertTrue(has(pinned, "DEP-004", "NOT_CHECKED", "package.json"));

        var empty = analyze("package.json", "{\"name\":\"demo\",\"version\":\"1.0.0\"}");
        assertTrue(has(empty, "DEP-002", "NOT_CHECKED", "package.json"));
        assertTrue(has(empty, "DEP-003", "NOT_CHECKED", "package.json"));
        assertTrue(has(empty, "DEP-004", "NOT_CHECKED", "package.json"));
    }

    @Test
    void npmRangesPassWhenEverySupportedLockfileFormatPinsThem() {
        for (int format : new int[]{1, 2, 3}) {
            List<Finding> findings = analyze(
                    "package.json", "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"^1.0.0\"}}",
                    "package-lock.json", lockFor(format)
            );
            assertEquals("PASS", category(findings, "DEP-002").getStatus(), "format " + format);
            assertEquals("PASS", category(findings, "DEP-003").getStatus(), "format " + format);
            assertEquals("PASS", category(findings, "DEP-004").getStatus(), "format " + format);
            assertFalse(findings.stream().anyMatch(finding -> "DEP-004".equals(finding.getRuleId())
                    && "WARNING".equals(finding.getStatus())), "format " + format);
        }
    }

    @Test
    void optionalAndPeerResolutionsWithoutInstalledEntriesStayNotChecked() {
        var findings = analyze("package.json", """
                {"name":"demo","version":"1.0.0",
                 "optionalDependencies":{"optional-lib":"^1.0.0"},
                 "peerDependencies":{"peer-lib":"^2.0.0"},
                 "devDependencies":{"dev-lib":"^3.0.0"}}
                """, "package-lock.json", """
                {"name":"demo","version":"1.0.0","lockfileVersion":3,
                 "packages":{
                   "":{"name":"demo","version":"1.0.0",
                        "optionalDependencies":{"optional-lib":"^1.0.0"},
                        "peerDependencies":{"peer-lib":"^2.0.0"},
                        "devDependencies":{"dev-lib":"^3.0.0"}},
                   "node_modules/dev-lib":{"version":"3.4.0","dev":true}
                 }}
                """);
        assertTrue(has(findings, "DEP-003", "NOT_CHECKED", "package.json"));
        assertTrue(has(findings, "DEP-004", "NOT_CHECKED", "package.json"));
        assertFalse(findings.stream().anyMatch(finding -> "DEP-003".equals(finding.getRuleId())
                && "FAIL".equals(finding.getStatus())));
    }

    @Test
    void npmLockfileDriftAndLockedVersionMismatchFailConsistency() {
        var drift = analyze("package.json",
                "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"^1.0.0\"}}",
                "package-lock.json", """
                        {"name":"demo","version":"1.0.0","lockfileVersion":3,
                         "packages":{
                           "":{"name":"demo","version":"1.0.0","dependencies":{"alpha":"~1.0.0","extra":"1.0.0"}},
                           "node_modules/alpha":{"version":"1.5.0"}
                         }}
                        """);
        assertTrue(has(drift, "DEP-003", "FAIL", "package.json"));
        assertTrue(has(drift, "DEP-004", "WARNING", "package.json"));

        var mismatch = analyze("package.json",
                "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"1.0.0\"}}",
                "package-lock.json", """
                        {"name":"demo","version":"1.0.0","lockfileVersion":2,
                         "packages":{
                           "":{"name":"demo","version":"1.0.0","dependencies":{"alpha":"1.0.0"}},
                           "node_modules/alpha":{"version":"9.0.0"}
                         }}
                        """);
        assertTrue(has(mismatch, "DEP-003", "FAIL", "package.json"));

        var missingEntry = analyze("package.json",
                "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"1.0.0\"}}",
                "package-lock.json", """
                        {"name":"demo","version":"1.0.0","lockfileVersion":1,
                         "dependencies":{"beta":{"version":"1.0.0"}}}
                        """);
        assertTrue(has(missingEntry, "DEP-003", "FAIL", "package.json"));

        var identity = analyze("package.json",
                "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"1.0.0\"}}",
                "package-lock.json", """
                        {"name":"other","version":"9.9.9","lockfileVersion":1,
                         "dependencies":{"alpha":{"version":"1.0.0"}}}
                        """);
        assertTrue(has(identity, "DEP-003", "FAIL", "package.json"));
    }

    @Test
    void npmDuplicateAndConflictingDeclarationsAreDistinguished() {
        var duplicate = analyze("package.json", """
                {"name":"demo","version":"1.0.0",
                 "dependencies":{"alpha":"1.0.0"},"devDependencies":{"alpha":"1.0.0"}}
                """);
        assertTrue(has(duplicate, "DEP-008", "WARNING", "package.json"));

        var conflict = analyze("package.json", """
                {"name":"demo","version":"1.0.0",
                 "dependencies":{"alpha":"1.0.0"},"devDependencies":{"alpha":"2.0.0"}}
                """);
        assertTrue(has(conflict, "DEP-008", "FAIL", "package.json"));
    }

    @Test
    void duplicateJsonDependencyKeysAreRejectedWithoutPartialComparison() {
        var duplicate = analyze("package.json",
                "{\"dependencies\":{\"alpha\":\"1.0.0\",\"alpha\":\"2.0.0\"}}");
        assertTrue(has(duplicate, "DEP-001", "FAIL", "package.json"));
        assertTrue(has(duplicate, "DEP-008", "FAIL", "package.json"));
        assertTrue(has(duplicate, "DEP-002", "NOT_CHECKED", "package.json"));
        assertTrue(duplicate.stream().noneMatch(finding -> "PASS".equals(finding.getStatus())));
    }

    @Test
    void workspacesOverridesBundledDeclarationsAndPrivateSourcesStayNotChecked() {
        for (String manifest : List.of(
                "{\"name\":\"demo\",\"version\":\"1.0.0\",\"workspaces\":[\"packages/*\"],\"dependencies\":{\"alpha\":\"^1.0.0\"}}",
                "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"^1.0.0\"},\"overrides\":{\"alpha\":\"1.0.0\"}}",
                "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"^1.0.0\"},\"bundledDependencies\":[\"alpha\"]}"
        )) {
            var findings = analyze("package.json", manifest);
            for (String rule : List.of("DEP-002", "DEP-003", "DEP-004", "DEP-008")) {
                assertTrue(has(findings, rule, "NOT_CHECKED", "package.json"), rule);
            }
            assertEquals("PASS", category(findings, "DEP-001").getStatus());
        }

        var linked = analyze("package.json",
                "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"file:../alpha\"}}",
                "package-lock.json", """
                        {"name":"demo","version":"1.0.0","lockfileVersion":3,
                         "packages":{
                           "":{"name":"demo","version":"1.0.0","dependencies":{"alpha":"file:../alpha"}},
                           "node_modules/alpha":{"link":true,"resolved":"../alpha"}
                         }}
                        """);
        assertTrue(has(linked, "DEP-003", "NOT_CHECKED", "package.json"));
        assertTrue(has(linked, "DEP-004", "NOT_CHECKED", "package.json"));
    }

    @Test
    void directoryScopesRemainIsolated() {
        var findings = analyze(
                "app/package.json", "{\"name\":\"app\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"1.0.0\"}}",
                "app/package-lock.json", """
                        {"name":"app","version":"1.0.0","lockfileVersion":3,
                         "packages":{"":{"name":"app","version":"1.0.0","dependencies":{"alpha":"1.0.0"}},
                           "node_modules/alpha":{"version":"1.0.0"}}}
                        """,
                "tools/package.json", "{\"name\":\"tools\",\"version\":\"1.0.0\",\"dependencies\":{\"beta\":\"^2.0.0\"}}"
        );
        assertTrue(has(findings, "DEP-002", "PASS", "app/package-lock.json"));
        assertTrue(has(findings, "DEP-003", "PASS", "app/package.json"));
        assertTrue(has(findings, "DEP-002", "WARNING", "tools/package.json"));
        assertTrue(has(findings, "DEP-003", "NOT_CHECKED", "tools/package.json"));
        assertFalse(findings.stream().anyMatch(finding -> "tools/package.json".equals(finding.getFilePath())
                && "DEP-003".equals(finding.getRuleId()) && "PASS".equals(finding.getStatus())));
    }

    @Test
    void lockOnlyUnsupportedManagersAndBinaryInputsAreReportedAsCoverageGaps() {
        var lockOnly = analyze("package-lock.json", lockFor(3));
        assertTrue(has(lockOnly, "DEP-002", "NOT_CHECKED", "package-lock.json"));
        assertTrue(has(lockOnly, "DEP-003", "NOT_CHECKED", "package-lock.json"));
        assertTrue(has(lockOnly, "DEP-004", "NOT_CHECKED", "package-lock.json"));

        var unsupported = analyze("build.gradle", "dependencies { }");
        assertTrue(has(unsupported, "DEPENDENCIES.NOT_CHECKED", "NOT_CHECKED", "build.gradle"));
        assertTrue(has(unsupported, "DEP-001", "NOT_CHECKED", null));

        var noFiles = service.analyze(new ProjectContext("MULTIPART_FILES", "empty", List.of()));
        assertTrue(has(noFiles, "DEP-001", "NOT_CHECKED", null));

        List<MultipartFile> binary = List.of(new MockMultipartFile(
                "files", "pom.xml", "application/octet-stream", new byte[]{0, 1, 2}));
        var binaryFindings = service.analyze(input.buildContext(binary, "binary"));
        assertTrue(has(binaryFindings, "DEPENDENCIES.NOT_CHECKED", "NOT_CHECKED", "pom.xml"));
        assertTrue(has(binaryFindings, "DEP-001", "NOT_CHECKED", "pom.xml"));
    }

    @Test
    void malformedManifestStructureFailsWithoutPartialValues() {
        var malformed = analyze("pom.xml", "<project><dependencies><dependency>");
        assertTrue(has(malformed, "DEP-001", "FAIL", "pom.xml"));
        assertTrue(malformed.stream().noneMatch(finding -> "PASS".equals(finding.getStatus())));

        var unsupportedLock = analyze("package.json",
                "{\"name\":\"demo\",\"version\":\"1.0.0\",\"dependencies\":{\"alpha\":\"1.0.0\"}}",
                "package-lock.json", "{\"lockfileVersion\":4}");
        assertTrue(has(unsupportedLock, "DEPENDENCIES.NOT_CHECKED", "NOT_CHECKED", "package-lock.json"));
        assertTrue(has(unsupportedLock, "DEP-001", "NOT_CHECKED", "package-lock.json"));
        assertTrue(has(unsupportedLock, "DEP-002", "NOT_CHECKED", "package.json"));
    }

    @Test
    void projectEntryLimitPreventsUnboundedAnalysis() {
        List<MultipartFile> files = new ArrayList<>();
        for (int index = 0; index < 12; index++) {
            files.add(file("project-" + index + "/pom.xml", manyDependencyPom(index)));
        }
        List<Finding> findings = service.analyze(input.buildContext(files, "entry-limit"));
        assertTrue(has(findings, "DEPENDENCIES.LIMIT", "NOT_CHECKED", "project-11/pom.xml"));
        assertTrue(findings.stream().anyMatch(finding -> "DEP-001".equals(finding.getRuleId())
                && "NOT_CHECKED".equals(finding.getStatus())));
    }

    @Test
    void findingsWithholdDependencyVersionsPropertiesAndRegistrySources() {
        List<Finding> findings = analyze(
                "pom.xml", """
                        <project xmlns="http://maven.apache.org/POM/4.0.0">
                          <modelVersion>4.0.0</modelVersion>
                          <artifactId>demo</artifactId>
                          <properties><version.marker>SyntheticMavenPropertyValueNeverEcho</version.marker></properties>
                          <dependencies>
                            <dependency><groupId>com.example</groupId><artifactId>alpha</artifactId>
                              <version>${version.marker}</version></dependency>
                            <dependency><groupId>com.example</groupId><artifactId>beta</artifactId>
                              <version>1.0.0-SyntheticSnapshotNeverEcho</version></dependency>
                          </dependencies>
                        </project>
                        """,
                "package.json", """
                        {"name":"demo","version":"1.0.0",
                         "dependencies":{"alpha":"SyntheticNpmRangeNeverEcho"},
                         "devDependencies":{"alpha":"SyntheticNpmRangeNeverEcho"}}
                        """
        );
        assertRedacted(findings, "SyntheticMavenPropertyValueNeverEcho", "SyntheticSnapshotNeverEcho",
                "SyntheticNpmRangeNeverEcho", "com.example", "alpha", "beta");
        for (Finding finding : findings) {
            if (finding.getRuleId().startsWith("DEP-")) {
                assertEquals("dependency-metadata (values withheld)", finding.getMaskedEvidence());
            }
        }
    }

    private List<Finding> analyze(String... pathAndContent) {
        List<MultipartFile> files = new ArrayList<>();
        for (int index = 0; index < pathAndContent.length; index += 2) {
            files.add(file(pathAndContent[index], pathAndContent[index + 1]));
        }
        return service.analyze(input.buildContext(files, "dependency-test"));
    }

    private static MultipartFile file(String path, String content) {
        return new MockMultipartFile("files", path, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    private static String lockFor(int format) {
        if (format == 1) {
            return """
                    {"name":"demo","version":"1.0.0","lockfileVersion":1,"requires":true,
                     "dependencies":{"alpha":{"version":"1.5.0"}}}
                    """;
        }
        return """
                {"name":"demo","version":"1.0.0","lockfileVersion":%d,"requires":true,
                 "packages":{
                   "":{"name":"demo","version":"1.0.0","dependencies":{"alpha":"^1.0.0"}},
                   "node_modules/alpha":{"version":"1.5.0"}
                 }}
                """.formatted(format);
    }

    private static String manyDependencyPom(int project) {
        StringBuilder pom = new StringBuilder("<project xmlns=\"http://maven.apache.org/POM/4.0.0\">")
                .append("<modelVersion>4.0.0</modelVersion><artifactId>project-").append(project)
                .append("</artifactId><dependencies>");
        for (int index = 0; index < DependencyManifestParser.MAX_DECLARATIONS; index++) {
            pom.append("<dependency><groupId>com.example</groupId><artifactId>library-").append(index)
                    .append("</artifactId><version>1.0.0</version></dependency>");
        }
        return pom.append("</dependencies></project>").toString();
    }

    private static Set<String> ruleIds(List<Finding> findings) {
        return findings.stream().map(Finding::getRuleId).collect(java.util.stream.Collectors.toSet());
    }

    private static Finding category(List<Finding> findings, String rule) {
        return findings.stream().filter(finding -> rule.equals(finding.getRuleId())).findFirst().orElseThrow();
    }

    private static boolean has(List<Finding> findings, String rule, String status, String path) {
        return findings.stream().anyMatch(finding -> rule.equals(finding.getRuleId())
                && status.equals(finding.getStatus())
                && (path == null ? finding.getFilePath() == null : path.equals(finding.getFilePath())));
    }

    private static void assertRedacted(List<Finding> findings, String... markers) {
        for (Finding finding : findings) {
            String text = String.join(" ",
                    finding.getName() == null ? "" : finding.getName(),
                    finding.getExplanation() == null ? "" : finding.getExplanation(),
                    finding.getSuggestedAction() == null ? "" : finding.getSuggestedAction(),
                    finding.getRecommendation() == null ? "" : finding.getRecommendation(),
                    finding.getMaskedEvidence() == null ? "" : finding.getMaskedEvidence(),
                    String.join(" ", finding.getLimitations() == null ? List.of() : finding.getLimitations())
            );
            for (String marker : markers) {
                assertFalse(text.contains(marker), "Finding leaked " + marker + ": " + text);
            }
        }
    }
}
