package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PipelineProjectAnalyzerTest {
    private static final String WORKFLOW = ".github/workflows/review.yml";
    private final PipelineProjectAnalyzer analyzer = new PipelineProjectAnalyzer(new SecretDetectionService());

    @Test
    void riskyWorkflowReportsPrivilegeMutableActionsCredentialsAndUntrustedInterpolation() throws Exception {
        var report = evaluate(WORKFLOW, fixture("risky.yml"));
        assertRule(report, "CICD-002", "WARNING", 3);
        assertRule(report, "CICD-003", "WARNING", 11);
        assertRule(report, "CICD-004", "WARNING", 2);
        assertRule(report, "CICD-005", "FAIL", 9);
        assertRule(report, "CICD-006", "WARNING", 12);
        assertRule(report, "CICD-007", "WARNING", 6);
        assertRule(report, "CICD-009", "WARNING", 6);
        assertFalse(report.findings().stream().anyMatch(f -> String.join(" ", f.getExplanation(), f.getMaskedEvidence())
                .contains("SyntheticPipelineLiteral987")));
    }

    @Test
    void recognizesPinnedActionsAndLinkedValidationButDoesNotVerifyHostControls() throws Exception {
        var report = evaluate(WORKFLOW, fixture("corrected.yml"));
        assertRule(report, "CICD-001", "PASS", 1);
        assertRule(report, "CICD-003", "PASS", 10);
        assertRule(report, "CICD-008", "PASS", 13);
        assertRule(report, "CICD-009", "NOT_CHECKED", 13);
        assertEquals(List.of(new ProjectAnalyzerFileResult(WORKFLOW, FileAnalysisStatus.ANALYZED)), report.files());
    }

    @Test
    void evaluatesGitLabBuildTestTimeoutAndManualDeployment() throws Exception {
        var report = evaluate(".gitlab-ci.yml", fixture("gitlab.yml"));
        assertRule(report, "CICD-001", "PASS", 1);
        assertRule(report, "CICD-007", "PASS", 3);
        assertRule(report, "CICD-008", "PASS", 10);
        assertRule(report, "CICD-009", "NOT_CHECKED", 10);
    }

    @Test
    void unresolvedReuseAndMissingValidationAreDistinguished() {
        var reusable = evaluate(WORKFLOW, "on: push\njobs:\n  reused:\n    uses: ./.github/workflows/inner.yml\n");
        assertRule(reusable, "CICD-001", "NOT_CHECKED", 1);
        var unsupported = evaluate("Jenkinsfile", "pipeline { stages {} }");
        assertRule(unsupported, "CICD.INPUT", "NOT_CHECKED", null);
        var noTests = evaluate(WORKFLOW, "on: push\njobs:\n  build:\n    steps: [{run: 'npm run build'}]\n");
        assertRule(noTests, "CICD-001", "WARNING", 1);
    }

    @Test
    void stageNamesAndUnlinkedBuildDoNotEstablishDeploymentValidation() {
        var report = evaluate(WORKFLOW, """
                on: workflow_dispatch
                jobs:
                  verify:
                    steps: [{run: 'mvn verify'}]
                  release:
                    environment: production
                    steps: [{run: 'echo deploying'}]
                """);
        assertRule(report, "CICD-008", "WARNING", 6);
    }

    @Test
    void circularValidationDoesNotPassDeploymentPrerequisites() {
        var report = evaluate(WORKFLOW, """
                on: workflow_dispatch
                jobs:
                  verify:
                    needs: secondary
                    steps: [{run: 'mvn verify'}]
                  secondary:
                    needs: verify
                    steps: [{run: 'echo review'}]
                  release:
                    needs: verify
                    environment: production
                    steps: [{run: 'echo deploying'}]
                """);
        assertRule(report, "CICD-008", "NOT_CHECKED", 10);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jobs: [", "jobs: {}\njobs: {}\n", "jobs: !!set {k: null}", "x: &value string\ny: *value", "---\njobs: {}\n---\njobs: {}"})
    void rejectsMalformedDuplicateTaggedAliasedOrMultiDocumentInput(String content) {
        var report = evaluate(WORKFLOW, content);
        assertRule(report, "CICD.PARSE_ERROR", "NOT_CHECKED", null);
        assertEquals(FileAnalysisStatus.PARSE_ERROR, report.files().get(0).status());
    }

    @Test
    void boundsPipelineFilesJobsAndSteps() {
        var jobs = new StringBuilder("on: push\njobs:\n");
        for (int i = 0; i < 41; i++) jobs.append("  job-").append(i).append(": {}\n");
        for (String content : List.of(jobs.toString(), "jobs:\n  job:\n    steps:\n" + "      - run: test\n".repeat(61),
                "#" + "x".repeat(PipelineYaml.MAX_CHARS))) {
            var report = evaluate(WORKFLOW, content);
            assertRule(report, "CICD.LIMIT", "NOT_CHECKED", null);
            assertTrue(report.files().stream().noneMatch(f -> f.status() == FileAnalysisStatus.ANALYZED));
        }
    }

    private static String fixture(String name) throws Exception {
        return Files.readString(Path.of("src/test/resources/pipeline-analysis", name));
    }

    private ProjectAnalyzer.Evaluation evaluate(String path, String content) {
        return analyzer.evaluate(new ProjectContext("MULTIPART_FILES", "pipeline",
                List.of(new ProjectFile(path, ProjectFileType.CI_CONFIG, content.length(), true, content))));
    }

    private static void assertRule(ProjectAnalyzer.Evaluation report, String id, String status, Integer line) {
        Finding result = report.findings().stream().filter(f -> id.equals(f.getRuleId())).findFirst().orElseThrow();
        assertEquals(status, result.getStatus(), id);
        if (line != null) assertEquals(line, result.getLineNumber(), id);
    }
}
