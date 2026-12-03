package com.shipshape.backend.integration;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.exception.BadRequestException;
import com.shipshape.backend.service.ProjectAnalyzer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "shipshape.limits.multipart-concurrency=1", "shipshape.limits.analyzer-concurrency=2",
        "shipshape.limits.analyzer-timeout-ms=600", "shipshape.limits.project-analysis-timeout-ms=5000"
})
class ProjectAnalyzerIsolationIntegrationTest {
    private static final String BOUNDARY = "shipshape-test-fixture";

    @TempDir
    static Path spool;

    @DynamicPropertySource
    static void multipartLocation(DynamicPropertyRegistry properties) {
        properties.add("spring.servlet.multipart.location", () -> spool.toString());
    }

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper mapper;

    @MockitoBean(name = "DOCKERFILE")
    ProjectAnalyzer dockerfile;

    @MockitoBean(name = "COMPOSE")
    ProjectAnalyzer compose;

    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();

    @Test
    void timedOutAnalyzerRetainsAdmissionAfterHttpResponseAndMultipartCleanup() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var exit = new CountDownLatch(1);
        when(dockerfile.analyze(any())).thenAnswer(call -> {
            started.countDown();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (true) {
                try {
                    if (exit.await(end - System.nanoTime(), TimeUnit.NANOSECONDS)) return passing();
                    throw new AssertionError("Fixture was not released");
                } catch (InterruptedException expected) {
                    interrupted.countDown();
                }
            }
        });
        when(compose.analyze(any())).thenReturn(passing());

        var first = client.sendAsync(upload(), HttpResponse.BodyHandlers.ofString());
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS));
            var response = first.get(5, TimeUnit.SECONDS);
            assertEquals(200, response.statusCode());
            var body = mapper.readTree(response.body());
            assertEquals("NOT_CHECKED", status(body, "DOCKERFILE"));
            assertEquals("PASS", status(body, "COMPOSE"));
            assertFalse(body.path("coverageComplete").asBoolean());
            assertTrue(interrupted.await(2, TimeUnit.SECONDS));
            assertSpoolCleaned();
            var rejected = send(upload());
            assertEquals(503, rejected.statusCode());
            assertEquals("Project upload capacity exceeded", mapper.readTree(rejected.body()).path("error").asString());
            assertEquals(200, send(request("/api/health").GET().build()).statusCode());
        } finally {
            exit.countDown();
        }
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (true) {
            int status = send(upload()).statusCode();
            if (status != 503 || System.nanoTime() >= until) {
                assertEquals(200, status);
                break;
            }
            Thread.sleep(10);
        }
        assertSpoolCleaned();
    }

    @Test
    void inventoryFailureIsSanitizedInTheRealJsonResponse() throws Exception {
        when(dockerfile.analyze(any())).thenReturn(passing());
        when(dockerfile.analyzedFiles(any(), any())).thenThrow(new BadRequestException("synthetic exception marker"));
        when(compose.analyze(any())).thenReturn(passing());

        var response = send(upload());
        assertEquals(200, response.statusCode());
        var body = mapper.readTree(response.body());
        assertEquals("ERROR", body.path("overallStatus").asString());
        assertEquals("ERROR", status(body, "DOCKERFILE"));
        assertEquals("PASS", status(body, "COMPOSE"));
        assertTrue(response.body().contains("ANALYZER.ERROR"));
        assertFalse(response.body().contains("synthetic exception marker"));
        assertFalse(response.body().contains("fixture raw content"));
        assertSpoolCleaned();
    }

    private static List<Finding> passing() {
        return List.of(new Finding("Fixture check", "PASS", "Checked", "None"));
    }

    private static String status(JsonNode body, String name) {
        for (JsonNode module : body.path("modules")) {
            if (name.equals(module.path("module").asString())) return module.path("status").asString();
        }
        throw new AssertionError("Missing module " + name);
    }

    private HttpRequest upload() {
        String body = "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\"fixture.txt\""
                + "\r\nContent-Type: text/plain\r\n\r\nfixture raw content\r\n--" + BOUNDARY + "--\r\n";
        return request("/api/projects/analyze/files").header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(8));
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static void assertSpoolCleaned() throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        do {
            try (var entries = Files.list(spool)) {
                if (entries.findAny().isEmpty()) return;
            }
            Thread.sleep(10);
        } while (System.nanoTime() < until);
        throw new AssertionError("Temporary upload data remained after MVC cleanup");
    }
}
