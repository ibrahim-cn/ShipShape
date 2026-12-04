package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.FindingSeverity;
import com.shipshape.backend.dto.FindingStatus;
import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.ModuleSummary;
import com.shipshape.backend.dto.ProjectAnalysisResponse;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileSummary;
import com.shipshape.backend.dto.ProjectFileType;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

@Service
public class ProjectAnalysisService implements AutoCloseable {
    private static final List<String> ALL_MODULES = List.of(
            "DOCKERFILE",
            "COMPOSE",
            "SECRETS",
            "ENVIRONMENT",
            "IGNORE",
            "SPRING_CONFIG",
            "DEPENDENCIES",
            "HEALTH_RELIABILITY",
            "CI_CD",
            "VULNERABILITIES"
    );
    private static final Set<String> VALID_STATUSES = Set.of(FindingStatus.PASS, FindingStatus.WARNING, FindingStatus.FAIL,
            FindingStatus.NOT_CHECKED, FindingStatus.NOT_APPLICABLE, FindingStatus.ERROR);

    private static final List<String> LIMITATIONS = List.of(
            "Servlet multipart may spool uploaded parts to temporary storage; the application reads bytes only for the request and does not persist uploaded files.",
            "The shared project pipeline includes Dockerfile, Compose, secret, environment, ignore-file, Spring Boot, dependency manifest, health/reliability, CI/CD, and vulnerability checks.",
            "Health and reliability checks inspect supplied static configuration only; runtime health, container enforcement, and platform behavior are not verified.",
            "A passing static secret scan does not prove that credentials are valid, active, or that the project is production-ready.",
            "Static environment analysis does not resolve runtime values or prove that a deployment is production-ready.",
            "Ignore analysis evaluates uploaded policies and paths only, not Git tracking state or actual Docker build contents.",
            "Spring Boot checks evaluate supplied production candidates only; no external configuration or runtime profile is resolved.",
            "ZIP input reads supported files within archive limits; remote repository intake is not supported.",
            "Uploaded files are not executed or built. Opt-in advisory queries send only approved public package identities and exact versions.",
            "A timed-out analyzer is asked to stop. If it ignores interruption, it retains worker and upload capacity until it exits."
    );

    private final ProjectInputService projectInputService;
    private final Map<String, ProjectAnalyzer> analyzers;
    private final ThreadPoolExecutor workers;
    private final long analyzerTimeoutNanos;
    private final long projectTimeoutNanos;
    private final Set<AnalyzerTask> active = ConcurrentHashMap.newKeySet();

    ProjectAnalysisService(ProjectInputService projectInputService, List<ProjectAnalyzer> analyzers) {
        this(projectInputService, analyzers.stream()
                .collect(Collectors.toMap(ProjectAnalyzer::module, analyzer -> analyzer)), 4, 2000, 10000);
    }

    @Autowired
    public ProjectAnalysisService(ProjectInputService projectInputService, Map<String, ProjectAnalyzer> analyzers,
                                  @Value("${shipshape.limits.analyzer-concurrency:4}") int concurrency,
                                  @Value("${shipshape.limits.analyzer-timeout-ms:2000}") long analyzerTimeoutMs,
                                  @Value("${shipshape.limits.project-analysis-timeout-ms:10000}") long projectTimeoutMs) {
        if (concurrency < 1 || analyzerTimeoutMs < 1 || projectTimeoutMs < 1) {
            throw new IllegalArgumentException("Project analysis limits must be positive");
        }
        if (!ALL_MODULES.containsAll(analyzers.keySet())) {
            throw new IllegalArgumentException("Unrecognized project analyzer registration");
        }
        this.projectInputService = projectInputService;
        this.analyzers = Map.copyOf(analyzers);
        analyzerTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(analyzerTimeoutMs);
        projectTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(projectTimeoutMs);
        workers = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(concurrency), runnable -> {
                    Thread thread = new Thread(runnable, "shipshape-project-analyzer");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    ProjectAnalysisResponse analyzeFiles(List<MultipartFile> files, String projectName) {
        try (var lease = new ProjectUploadLease(() -> {})) {
            return analyzeFiles(files, projectName, lease);
        }
    }

    public ProjectAnalysisResponse analyzeFiles(List<MultipartFile> files, String projectName, ProjectUploadLease lease) {
        return analyze(projectInputService.buildContext(files, projectName), lease);
    }

    public ProjectAnalysisResponse analyzeArchive(MultipartFile archive, String projectName, ProjectUploadLease lease) {
        return analyze(projectInputService.buildArchiveContext(archive, projectName), lease);
    }

    private ProjectAnalysisResponse analyze(ProjectContext context, ProjectUploadLease lease) {
        long projectDeadline = System.nanoTime() + projectTimeoutNanos;

        List<Finding> findings = new ArrayList<>();
        Map<String, ModuleResult> moduleResults = new LinkedHashMap<>();
        Set<String> implementedModules = new LinkedHashSet<>();
        Map<String, FileAnalysisStatus> fileStatuses = new LinkedHashMap<>();

        // Registration supplies a trusted module ID without invoking any analyzer on this thread.
        for (String module : ALL_MODULES) {
            ProjectAnalyzer analyzer = analyzers.get(module);
            ModuleResult result;
            if (analyzer == null) {
                result = ModuleResult.only(notCheckedModuleFinding(module));
            } else {
                implementedModules.add(module);
                result = runAnalyzer(module, analyzer, context, projectDeadline, lease);
            }
            findings.addAll(result.findings());
            moduleResults.put(module, result);
            mergeFileStatuses(fileStatuses, result.files());
        }

        for (ProjectFile file : context.files()) {
            if (!fileStatuses.containsKey(file.path())) {
                fileStatuses.put(file.path(), defaultStatus(file));
            }
        }

        findings.addAll(inputFindings(context, fileStatuses));

        List<ModuleSummary> modules = moduleResults.entrySet().stream()
                .map(entry -> new ModuleSummary(
                        entry.getKey(),
                        FindingStatus.aggregate(entry.getValue().findings()),
                        entry.getValue().findings().size()
                ))
                .toList();

        List<String> implementedModuleList = List.copyOf(implementedModules);
        List<String> incompleteModules = moduleResults.entrySet().stream()
                .filter(entry -> entry.getValue().findings().stream().anyMatch(this::isUnresolvedFinding)
                        || entry.getValue().files().stream()
                        .anyMatch(file -> file.status() == FileAnalysisStatus.PARSE_ERROR))
                .map(Map.Entry::getKey)
                .toList();
        List<String> notCheckedModules = moduleResults.entrySet().stream()
                .filter(entry -> FindingStatus.NOT_CHECKED.equals(
                        FindingStatus.aggregate(entry.getValue().findings())))
                .map(Map.Entry::getKey)
                .toList();

        boolean coverageComplete = moduleResults.keySet().containsAll(ALL_MODULES)
                && incompleteModules.isEmpty();

        List<ProjectFileSummary> inventory = context.files().stream()
                .map(file -> {
                    FileAnalysisStatus status = fileStatuses.getOrDefault(file.path(), defaultStatus(file));
                    return new ProjectFileSummary(
                            file.path(),
                            file.type(),
                            file.sizeBytes(),
                            file.textContent(),
                            status == FileAnalysisStatus.ANALYZED,
                            status
                    );
                })
                .toList();

        return new ProjectAnalysisResponse(
                context.source(),
                context.projectName(),
                FindingStatus.aggregate(findings),
                coverageComplete,
                implementedModuleList,
                incompleteModules,
                notCheckedModules,
                findings,
                modules,
                inventory,
                LIMITATIONS
        );
    }

    private ModuleResult runAnalyzer(String module, ProjectAnalyzer analyzer, ProjectContext context,
                                     long projectDeadline, ProjectUploadLease lease) {
        long start = System.nanoTime();
        long remaining = projectDeadline - start;
        if (remaining <= 0) return timedOut(module, true);
        if (Thread.currentThread().isInterrupted()) return cancelled(module);

        boolean projectLimited = remaining <= analyzerTimeoutNanos;
        var budget = new AnalyzerBudget(start + Math.min(remaining, analyzerTimeoutNanos), new AtomicBoolean());
        var task = new AnalyzerTask(budget, lease.retain(), module, analyzer, context);
        if (!submit(task)) {
            return unchecked(module, "ANALYZER.UNAVAILABLE", "Analyzer capacity was unavailable for this module.");
        }
        try {
            ModuleResult result = task.get(Math.max(0, budget.remaining()), TimeUnit.NANOSECONDS);
            budget.check(); // Also reject a result obtained after the deadline.
            return result;
        } catch (TimeoutException ex) {
            task.stop();
            return timedOut(module, projectLimited);
        } catch (InterruptedException ex) {
            task.stop();
            Thread.currentThread().interrupt();
            return cancelled(module);
        } catch (CancellationException ex) {
            return cancelled(module);
        } catch (ExecutionException ex) {
            if (budget.remaining() <= 0 || ex.getCause() instanceof TimeoutException) return timedOut(module, projectLimited);
            if (ex.getCause() instanceof InterruptedException || ex.getCause() instanceof CancellationException) {
                return cancelled(module);
            }
            return ModuleResult.only(analyzerErrorFinding(module));
        }
    }

    private static ModuleResult analyze(AnalyzerBudget budget, String module, ProjectAnalyzer analyzer, ProjectContext context)
            throws TimeoutException, InterruptedException {
        budget.check();
        var evaluation = analyzer instanceof ProjectAnalyzer.WithInventory withInventory
                ? Objects.requireNonNull(withInventory.evaluate(context)) : null;
        List<Finding> output = evaluation == null ? analyzer.analyze(context) : evaluation.findings();
        budget.check();
        if (output == null || output.isEmpty()) {
            return unchecked(module, "ANALYZER.NO_RESULT", "The analyzer returned no findings for this module.");
        }
        List<Finding> findings = new ArrayList<>(output.size());
        for (Finding finding : output) {
            findings.add(copyFinding(finding));
        }
        List<Finding> published = List.copyOf(findings);
        if (published.stream().anyMatch(f -> f.getStatus() == null || !VALID_STATUSES.contains(f.getStatus()))) {
            throw new IllegalStateException("Invalid analyzer result status");
        }
        if (evaluation != null) {
            List<ProjectAnalyzerFileResult> files = List.copyOf(evaluation.files());
            budget.check();
            return new ModuleResult(published, files);
        }
        List<Finding> callbackView = published.stream()
                .map(ProjectAnalysisService::copyFinding)
                .toList();
        budget.check(); // Do not start callback work after the deadline.
        List<ProjectAnalyzerFileResult> files = List.copyOf(analyzer.analyzedFiles(context, callbackView));
        budget.check();
        return new ModuleResult(published, files);
    }

    private static Finding copyFinding(Finding source) {
        Finding copy = new Finding();
        copy.setRuleId(source.getRuleId());
        copy.setCategory(source.getCategory());
        copy.setName(source.getName());
        copy.setStatus(source.getStatus());
        copy.setSeverity(source.getSeverity());
        copy.setExplanation(source.getExplanation());
        copy.setSuggestedAction(source.getSuggestedAction());
        copy.setRecommendation(source.getRecommendation());
        copy.setFilePath(source.getFilePath());
        copy.setLineNumber(source.getLineNumber());
        copy.setMaskedEvidence(source.getMaskedEvidence());
        copy.setServiceIdentifier(source.getServiceIdentifier());
        copy.setAdvisory(source.getAdvisory());
        copy.setLimitations(source.getLimitations());
        return copy;
    }

    private synchronized boolean submit(AnalyzerTask task) {
        active.add(task);
        try {
            workers.execute(task);
            return true;
        } catch (RejectedExecutionException ex) {
            task.finish(); // Not queued or running.
            return false;
        }
    }

    @PreDestroy
    @Override
    public synchronized void close() {
        if (workers.isShutdown()) return;
        workers.shutdown();
        List.copyOf(active).forEach(AnalyzerTask::stop);
        for (Runnable queued : workers.shutdownNow()) {
            ((AnalyzerTask) queued).finish();
        }
    }

    private final class AnalyzerTask extends FutureTask<ModuleResult> {
        private final AnalyzerBudget budget;
        private final ProjectUploadLease.Hold hold;

        AnalyzerTask(AnalyzerBudget budget, ProjectUploadLease.Hold hold, String module,
                     ProjectAnalyzer analyzer, ProjectContext context) {
            super(() -> analyze(budget, module, analyzer, context));
            this.budget = budget;
            this.hold = hold;
        }

        @Override
        public void run() {
            try {
                super.run();
            } finally {
                // Future cancellation can wake the caller long before the analyzer stops.
                finish();
            }
        }

        void stop() {
            budget.cancelled().set(true);
            cancel(true);
            if (workers.remove(this)) finish(); // Still queued; no worker will run it.
        }

        void finish() {
            active.remove(this);
            hold.close();
        }
    }

    private record AnalyzerBudget(long deadline, AtomicBoolean cancelled) {
        long remaining() { return deadline - System.nanoTime(); }

        void check() throws TimeoutException, InterruptedException {
            if (remaining() <= 0) throw new TimeoutException();
            if (cancelled.get()) throw new CancellationException();
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        }
    }

    private static ModuleResult timedOut(String module, boolean projectLimited) {
        return projectLimited
                ? unchecked(module, "ANALYZER.PROJECT_TIMEOUT", "The project analysis deadline expired before this module completed.")
                : unchecked(module, "ANALYZER.TIMEOUT", "This module exceeded its analysis deadline.");
    }

    private static ModuleResult cancelled(String module) {
        return unchecked(module, "ANALYZER.CANCELLED", "This module did not complete because analysis was cancelled.");
    }

    private static ModuleResult unchecked(String module, String ruleId, String description) {
        String retry = "Retry with fewer or smaller files and review the incomplete coverage.";
        return ModuleResult.only(new Finding(ruleId, module, module + " Analyzer", FindingStatus.NOT_CHECKED,
                FindingSeverity.LOW, description, retry, retry, null, null, null, List.of()));
    }

    private FileAnalysisStatus defaultStatus(ProjectFile file) {
        if (file.type() == ProjectFileType.UNSUPPORTED) {
            return FileAnalysisStatus.UNSUPPORTED;
        }
        return FileAnalysisStatus.NOT_ANALYZED;
    }

    private void mergeFileStatuses(Map<String, FileAnalysisStatus> statuses,
                                   List<ProjectAnalyzerFileResult> results) {
        if (results == null) {
            return;
        }
        for (ProjectAnalyzerFileResult result : results) {
            if (result == null || result.path() == null || result.status() == null) {
                continue;
            }
            FileAnalysisStatus current = statuses.get(result.path());
            if (current == null || statusRank(result.status()) > statusRank(current)) {
                statuses.put(result.path(), result.status());
            }
        }
    }

    private int statusRank(FileAnalysisStatus status) {
        return switch (status) {
            case NOT_ANALYZED -> 1;
            case UNSUPPORTED -> 2;
            case ANALYZED -> 3;
            case PARSE_ERROR -> 4;
        };
    }

    private boolean isUnresolvedFinding(Finding finding) {
        String status = finding.getStatus();
        return FindingStatus.ERROR.equals(status) || FindingStatus.NOT_CHECKED.equals(status);
    }

    private Finding notCheckedModuleFinding(String module) {
        String message = "The " + module + " analysis category is not implemented in this task.";
        return new Finding(
                "COVERAGE.NOT_CHECKED",
                module,
                module + " Analysis",
                FindingStatus.NOT_CHECKED,
                FindingSeverity.LOW,
                message,
                "Do not treat this category as production-ready.",
                "Do not treat this category as production-ready.",
                null,
                null,
                null,
                List.of("Incomplete analysis coverage is reported explicitly instead of assuming PASS.")
        );
    }

    private Finding analyzerErrorFinding(String module) {
        return new Finding(
                "ANALYZER.ERROR",
                module,
                module + " Analyzer",
                FindingStatus.ERROR,
                FindingSeverity.HIGH,
                "The analyzer failed before producing complete results.",
                "Review the submitted input and retry with a smaller, text-based project.",
                "Review the submitted input and retry with a smaller, text-based project.",
                null,
                null,
                null,
                List.of("Internal exception details are not exposed in API responses.")
        );
    }

    private List<Finding> inputFindings(ProjectContext context, Map<String, FileAnalysisStatus> fileStatuses) {
        List<Finding> findings = new ArrayList<>();

        for (ProjectFile file : context.files()) {
            if (file.type() == ProjectFileType.UNSUPPORTED) {
                findings.add(new Finding(
                        "INPUT.UNSUPPORTED_FILE",
                        "INPUT",
                        "Unsupported File",
                        FindingStatus.NOT_CHECKED,
                        FindingSeverity.LOW,
                        "The uploaded file could not be decoded as text or is binary, so it was not analyzed.",
                        "Upload text-based project files for static analysis.",
                        "Upload text-based project files for static analysis.",
                        file.path(),
                        null,
                        null,
                        List.of("Binary files are never executed or interpreted as source text.")
                ));
            }
        }

        boolean hasAnalyzedFile = fileStatuses.values().stream()
                .anyMatch(status -> status == FileAnalysisStatus.ANALYZED);
        if (!hasAnalyzedFile) {
            findings.add(new Finding(
                    "INPUT.NO_ANALYZABLE_FILE",
                    "INPUT",
                    "Analyzable Files",
                    FindingStatus.NOT_CHECKED,
                    FindingSeverity.LOW,
                    "No uploaded file matched a currently implemented analyzer.",
                    "Upload a Dockerfile, Compose file, configuration, or supported source file to use the implemented static rules.",
                    "Upload a Dockerfile, Compose file, configuration, or supported source file to use the implemented static rules.",
                    null,
                    null,
                    null,
                    List.of("Missing input is reported as not checked rather than PASS or NOT_APPLICABLE.")
            ));
        }

        return findings;
    }

    private record ModuleResult(List<Finding> findings, List<ProjectAnalyzerFileResult> files) {
        static ModuleResult only(Finding finding) { return new ModuleResult(List.of(finding), List.of()); }
    }
}
