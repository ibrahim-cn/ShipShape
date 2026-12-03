package com.shipshape.backend.service;

import com.shipshape.backend.controller.MultipartAdmissionFilter;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectAnalysisResponse;
import com.shipshape.backend.dto.ProjectAnalyzerFileResult;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectAnalyzerIsolationTest {
    @Test
    void inventoryFailureIsSanitizedAndDoesNotStopAnotherModule() {
        String fixture = "synthetic private input";
        var broken = new ProjectAnalyzer() {
            public String module() { return "DOCKERFILE"; }
            public List<Finding> analyze(ProjectContext context) { return passingFindings(); }
            public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
                throw new BadRequestException(fixture);
            }
        };
        try (var service = new ProjectAnalysisService(new ProjectInputService(),
                List.of(broken, analyzer("COMPOSE", ProjectAnalyzerIsolationTest::passingFindings)))) {
            var result = service.analyzeFiles(files(), "fixture");
            assertEquals("ERROR", status(result, "DOCKERFILE"));
            assertEquals("PASS", status(result, "COMPOSE"));
            assertTrue(result.incompleteModules().contains("DOCKERFILE"));
            assertFalse(result.findings().stream().anyMatch(f -> String.valueOf(f.getExplanation()).contains(fixture)));
        }
    }

    @Test
    void emptyAnalyzerOutputIsIncomplete() {
        try (var service = new ProjectAnalysisService(new ProjectInputService(), List.of(analyzer("DOCKERFILE", List::of)))) {
            var result = service.analyzeFiles(files(), "fixture");
            assertEquals("NOT_CHECKED", status(result, "DOCKERFILE"));
            assertTrue(result.incompleteModules().contains("DOCKERFILE"));
            assertTrue(result.notCheckedModules().contains("DOCKERFILE"));
        }
    }

    @Test
    void multipleFailuresAndInvalidOutputAreReportedInCanonicalOrder() {
        var wrongStatus = new Finding("Fixture check", "unexpected", "Unpublishable output", "None");
        var broken = analyzer("", () -> { throw new IllegalStateException("fixture exception detail"); });
        var stableId = new ProjectAnalyzer() {
            public String module() { throw new AssertionError("Registry already supplies the module ID"); }
            public List<Finding> analyze(ProjectContext context) { return passingFindings(); }
        };

        try (var service = service(Map.of("SECRETS", analyzer("", () -> List.of(wrongStatus)),
                "COMPOSE", stableId, "DOCKERFILE", broken), 2, 1000, 4000)) {
            var result = service.analyzeFiles(files(), "fixture");
            assertEquals(List.of("DOCKERFILE", "COMPOSE", "SECRETS"), result.implementedModules());
            assertEquals(List.of("DOCKERFILE", "COMPOSE", "SECRETS"),
                    result.modules().stream().limit(3).map(row -> row.module()).toList());
            assertEquals("ERROR", result.overallStatus());
            assertFalse(result.coverageComplete());
            assertEquals(List.of("DOCKERFILE", "SECRETS"), result.findings().stream()
                    .filter(f -> "ANALYZER.ERROR".equals(f.getRuleId())).map(Finding::getCategory).toList());
            assertFalse(result.findings().stream().anyMatch(f -> f.getExplanation().contains("fixture exception detail")
                    || f.getExplanation().contains("Unpublishable output")));
        }
    }

    @Test
    void timedOutAnalyzerRetainsAdmissionAndHealthyModuleRunsBeforeLateOutput() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        var releases = new AtomicInteger();
        var blocked = analyzer("", () -> {
            started.countDown();
            hold(finish, interrupted);
            return List.of(new Finding("Late output", "PASS", "Unpublishable output", "None"));
        });
        try (var service = service(Map.of("DOCKERFILE", blocked,
                "COMPOSE", analyzer("", ProjectAnalyzerIsolationTest::passingFindings)), 2, 400, 4000);
             var lease = new ProjectUploadLease(() -> { releases.incrementAndGet(); released.countDown(); })) {
            try {
                var result = service.analyzeFiles(files(), "fixture", lease);
                assertEquals(0, started.getCount());
                assertTrue(interrupted.await(2, TimeUnit.SECONDS));
                assertEquals("NOT_CHECKED", status(result, "DOCKERFILE"));
                assertEquals("PASS", status(result, "COMPOSE"));
                assertTrue(result.incompleteModules().contains("DOCKERFILE"));
                assertTrue(result.notCheckedModules().contains("DOCKERFILE"));
                assertTrue(result.findings().stream().anyMatch(f -> "ANALYZER.TIMEOUT".equals(f.getRuleId())));
                assertFalse(result.findings().stream().anyMatch(f -> "Late output".equals(f.getName())));
                lease.close();
                lease.close();
                assertEquals(1, released.getCount(), "A returned HTTP result cannot free the occupied upload slot");
            } finally {
                finish.countDown();
            }
            assertTrue(released.await(2, TimeUnit.SECONDS));
            assertEquals(1, releases.get());
        }
    }

    @Test
    void projectDeadlinePreventsDispatchOfRemainingModules() {
        var startCount = new AtomicInteger();
        var stop = new CountDownLatch(1);
        var blocked = analyzer("", () -> {
            hold(stop, new CountDownLatch(0));
            return passingFindings();
        });
        var shouldNotRun = analyzer("", () -> {
            startCount.incrementAndGet();
            return passingFindings();
        });
        try (var service = service(Map.of("DOCKERFILE", blocked, "COMPOSE", shouldNotRun), 2, 4000, 400)) {
            try {
                long start = System.nanoTime();
                var result = service.analyzeFiles(files(), "fixture");
                System.out.println("Controlled project deadline returned in "
                        + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + " ms for a 400 ms budget");
                assertEquals(0, startCount.get());
                assertEquals("NOT_CHECKED", result.overallStatus());
                assertTrue(result.incompleteModules().containsAll(List.of("DOCKERFILE", "COMPOSE")));
                assertEquals(2, result.findings().stream().filter(f -> "ANALYZER.PROJECT_TIMEOUT".equals(f.getRuleId())).count());
            } finally {
                stop.countDown();
            }
        }
    }

    @Test
    void shutdownInterruptsTheCallerWaitButDoesNotReleaseRunningWork() throws Exception {
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        var blocked = analyzer("", () -> {
            entered.countDown();
            hold(finish, interrupted);
            return passingFindings();
        });
        try (var service = service(Map.of("DOCKERFILE", blocked), 1, 5000, 8000);
             var lease = new ProjectUploadLease(released::countDown)) {
            var response = CompletableFuture.supplyAsync(() -> service.analyzeFiles(files(), "fixture", lease));
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                service.close();
                var result = response.get(2, TimeUnit.SECONDS);
                assertTrue(interrupted.await(2, TimeUnit.SECONDS));
                assertEquals("NOT_CHECKED", status(result, "DOCKERFILE"));
                assertTrue(result.findings().stream().anyMatch(f -> "ANALYZER.CANCELLED".equals(f.getRuleId())));
                lease.close();
                assertEquals(1, released.getCount());
            } finally {
                finish.countDown();
            }
            assertTrue(released.await(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void multipartAdmissionIsIndependentOfTheCompletedResponse() throws Exception {
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var result = new AtomicReference<ProjectAnalysisResponse>();
        var gate = new MultipartAdmissionFilter(1);
        var blocked = analyzer("", () -> {
            entered.countDown();
            hold(finish, new CountDownLatch(0));
            return passingFindings();
        });
        try (var service = service(Map.of("DOCKERFILE", blocked), 1, 750, 4000)) {
            try {
                gate.doFilter(uploadRequest(), new MockHttpServletResponse(), (request, response) -> {
                    var lease = (ProjectUploadLease) request.getAttribute(ProjectUploadLease.ATTRIBUTE);
                    result.set(service.analyzeFiles(files(), "fixture", lease));
                });
                assertEquals(0, entered.getCount());
                assertEquals("NOT_CHECKED", status(result.get(), "DOCKERFILE"));
                var rejected = new MockHttpServletResponse();
                gate.doFilter(uploadRequest(), rejected, (request, response) -> {
                    throw new AssertionError("Rejected request must not enter multipart parsing");
                });
                assertEquals(503, rejected.getStatus());
                assertEquals("{\"error\":\"Project upload capacity exceeded\"}", rejected.getContentAsString());
            } finally {
                finish.countDown();
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            boolean admitted = false;
            while (!admitted && System.nanoTime() < deadline) {
                var response = new MockHttpServletResponse();
                gate.doFilter(uploadRequest(), response, (request, accepted) -> {});
                admitted = response.getStatus() == 200;
                if (!admitted) Thread.sleep(10);
            }
            assertTrue(admitted, "Upload admission must recover when the worker exits");
        }
    }

    @Test
    void timedOutQueuedModuleIsRemovedWithoutRunningOrLeakingAdmission() throws Exception {
        var stop = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        var queuedStarts = new AtomicInteger();
        var blocked = analyzer("", () -> {
            hold(stop, new CountDownLatch(0));
            return passingFindings();
        });
        var queued = analyzer("", () -> {
            queuedStarts.incrementAndGet();
            return passingFindings();
        });
        try (var service = service(Map.of("DOCKERFILE", blocked, "COMPOSE", queued, "SECRETS", queued),
                1, 300, 5000); var lease = new ProjectUploadLease(released::countDown)) {
            try {
                var result = service.analyzeFiles(files(), "fixture", lease);
                assertEquals(List.of("DOCKERFILE", "COMPOSE", "SECRETS"), result.findings().stream()
                        .filter(f -> "ANALYZER.TIMEOUT".equals(f.getRuleId())).map(Finding::getCategory).toList());
                assertEquals(0, queuedStarts.get());
                lease.close();
                assertEquals(1, released.getCount());
            } finally {
                stop.countDown();
            }
            assertTrue(released.await(2, TimeUnit.SECONDS));
            assertEquals(0, queuedStarts.get());
        }
    }

    @Test
    void interruptingTheProjectCallerCancelsWorkAndPreservesItsInterruptFlag() throws Exception {
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        var result = new AtomicReference<ProjectAnalysisResponse>();
        var callerInterrupted = new AtomicReference<Boolean>();
        var blocked = analyzer("", () -> {
            entered.countDown();
            hold(finish, interrupted);
            return passingFindings();
        });
        try (var service = service(Map.of("DOCKERFILE", blocked), 1, 4000, 6000);
             var lease = new ProjectUploadLease(released::countDown)) {
            Thread caller = new Thread(() -> {
                result.set(service.analyzeFiles(files(), "fixture", lease));
                callerInterrupted.set(Thread.currentThread().isInterrupted());
            });
            caller.setDaemon(true);
            caller.start();
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                caller.interrupt();
                caller.join(2000);
                assertFalse(caller.isAlive());
                assertEquals(Boolean.TRUE, callerInterrupted.get());
                assertTrue(interrupted.await(2, TimeUnit.SECONDS));
                assertTrue(result.get().findings().stream().anyMatch(f -> "ANALYZER.CANCELLED".equals(f.getRuleId())));
                lease.close();
                assertEquals(1, released.getCount());
            } finally {
                finish.countDown();
            }
            assertTrue(released.await(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void callbackDoesNotStartAfterTheAnalyzerDeadline() {
        var callbackRan = new AtomicBoolean();
        var slowFinding = new Finding("Slow status", "PASS", "Checked", "None") {
            @Override
            public String getStatus() {
                try {
                    Thread.sleep(400);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return super.getStatus();
            }
        };
        var slow = new ProjectAnalyzer() {
            public String module() { return ""; }
            public List<Finding> analyze(ProjectContext context) { return List.of(slowFinding); }
            public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
                callbackRan.set(true);
                return List.of();
            }
        };
        try (var service = service(Map.of("DOCKERFILE", slow), 1, 200, 5000)) {
            var result = service.analyzeFiles(files(), "fixture");
            assertEquals("NOT_CHECKED", status(result, "DOCKERFILE"));
            assertFalse(callbackRan.get(), "A callback must not start after the analyzer deadline");
        }
    }

    @Test
    void callbackCannotMutatePublishedFindings() {
        var published = new Finding("FIXTURE.CHECK", "DOCKERFILE", "Fixture check", "PASS", "INFO",
                "Checked", "None", "None", null, null, null, List.of());
        var mutating = new ProjectAnalyzer() {
            public String module() { return ""; }
            public List<Finding> analyze(ProjectContext context) { return List.of(published); }
            public List<ProjectAnalyzerFileResult> analyzedFiles(ProjectContext context, List<Finding> findings) {
                findings.get(0).setStatus("BOGUS");
                findings.get(0).setName(null);
                findings.get(0).getLimitations().add("mutated");
                return List.of();
            }
        };
        try (var service = service(Map.of("DOCKERFILE", mutating), 1, 2000, 5000)) {
            var result = service.analyzeFiles(files(), "fixture");
            var finding = result.findings().stream()
                    .filter(f -> "FIXTURE.CHECK".equals(f.getRuleId())).findFirst().orElseThrow();
            assertEquals("PASS", finding.getStatus());
            assertEquals("Fixture check", finding.getName());
            assertTrue(finding.getLimitations().isEmpty());
        }
    }

    private static MockHttpServletRequest uploadRequest() {
        var request = new MockHttpServletRequest("POST", "/api/projects/analyze/files");
        request.setContentType("multipart/form-data; boundary=fixture");
        return request;
    }

    private static void hold(CountDownLatch finish, CountDownLatch interrupted) {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (true) {
            try {
                if (finish.await(limit - System.nanoTime(), TimeUnit.NANOSECONDS)) return;
                throw new AssertionError("Fixture was not released");
            } catch (InterruptedException ex) {
                interrupted.countDown();
            }
        }
    }

    private static ProjectAnalysisService service(Map<String, ProjectAnalyzer> analyzers, int workers,
                                                   long analyzerMs, long projectMs) {
        return new ProjectAnalysisService(new ProjectInputService(), analyzers, workers, analyzerMs, projectMs);
    }

    private static ProjectAnalyzer analyzer(String module, Supplier<List<Finding>> work) {
        return new ProjectAnalyzer() {
            public String module() { return module; }
            public List<Finding> analyze(ProjectContext context) { return work.get(); }
        };
    }

    private static List<Finding> passingFindings() {
        return List.of(new Finding("Fixture check", "PASS", "Checked", "None"));
    }

    private static List<MultipartFile> files() {
        return List.of(new MockMultipartFile("files", "fixture.txt", "text/plain", "example".getBytes(StandardCharsets.UTF_8)));
    }

    private static String status(ProjectAnalysisResponse result, String module) {
        return result.modules().stream().filter(row -> row.module().equals(module)).findFirst().orElseThrow().status();
    }
}
