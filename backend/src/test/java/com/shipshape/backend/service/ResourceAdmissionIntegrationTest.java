package com.shipshape.backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.multipart.MultipartResolver;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "shipshape.limits.website-concurrency=1", "shipshape.limits.multipart-concurrency=1"
})
@Import(ResourceAdmissionIntegrationTest.NetworkFixtures.class)
class ResourceAdmissionIntegrationTest {
    private static final String BOUNDARY = "shipshape-test-boundary";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);

    @TempDir
    static Path spool;

    @DynamicPropertySource
    static void multipartLocation(DynamicPropertyRegistry properties) {
        properties.add("spring.servlet.multipart.location", () -> spool.toString());
    }

    @LocalServerPort
    int port;

    @Autowired
    BlockingDns dns;

    @MockitoSpyBean
    ProjectInputService input;

    @MockitoSpyBean
    MultipartResolver multipartResolver;

    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();

    @Test
    void independentAdmissionsKeepHealthResponsiveAndHoldUploadSlotThroughCleanup() throws Exception {
        var enteredAnalysis = new CountDownLatch(1);
        var finishAnalysis = new CountDownLatch(1);
        var enteredCleanup = new CountDownLatch(1);
        var finishCleanup = new CountDownLatch(1);
        doAnswer(call -> {
            enteredAnalysis.countDown();
            await(finishAnalysis);
            return call.callRealMethod();
        }).when(input).buildContext(anyList(), eq("hold"));
        doAnswer(call -> {
            org.springframework.web.multipart.MultipartHttpServletRequest request = call.getArgument(0);
            if ("yes".equals(request.getHeader("X-Hold-Cleanup"))) {
                enteredCleanup.countDown();
                await(finishCleanup);
            }
            return call.callRealMethod();
        }).when(multipartResolver).cleanupMultipart(any());

        var blockedUpload = client.sendAsync(upload("hold", "fixture", true), HttpResponse.BodyHandlers.ofString());
        try {
            await(enteredAnalysis);
            Set<Path> activeParts = parts();
            assertFalse(activeParts.isEmpty(), "Expected a real temporary servlet part");
            // This missing boundary would produce HTTP 400 if MVC tried to parse it before admission.
            assertError(send(missingBoundary()), 503, "Project upload capacity exceeded");
            assertEquals(activeParts, parts());

            var blockedWebsite = client.sendAsync(website("held.invalid"), HttpResponse.BodyHandlers.ofString());
            await(dns.entered);
            assertError(send(website("over-capacity.invalid")), 503, "Website check capacity exceeded");
            var health = send(request("/api/health").GET().build());
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains("\"status\":\"UP\""));

            finishAnalysis.countDown();
            await(enteredCleanup);
            assertEquals(activeParts, parts());
            assertError(send(missingBoundary()), 503, "Project upload capacity exceeded");
            finishCleanup.countDown();
            dns.release.countDown();
            assertEquals(200, blockedUpload.get(5, TimeUnit.SECONDS).statusCode());
            assertEquals(200, blockedWebsite.get(5, TimeUnit.SECONDS).statusCode());
            awaitEmptySpool();
            assertAcceptedWhenRecovered(website("available.invalid"));
            assertAcceptedWhenRecovered(upload("recovered", "fixture", false));
            awaitEmptySpool();
        } finally {
            finishAnalysis.countDown();
            finishCleanup.countDown();
            dns.release.countDown();
        }
    }

    @Test
    void cleansTemporaryPartsOnOversizeAndMalformedRejection() throws Exception {
        doAnswer(call -> {
            assertFalse(parts().isEmpty(), "Oversize application rejection must follow actual spooling");
            return call.callRealMethod();
        }).when(input).buildContext(anyList(), eq("oversize"));
        assertError(send(upload("oversize", "x".repeat(ProjectInputService.MAX_FILE_BYTES + 1), false)),
                400, "Uploaded file is too large");
        awaitEmptySpool();

        assertError(send(multipart(partStart() + "incomplete fixture").build()), 400, "Request failed");
        awaitEmptySpool();
        assertAcceptedWhenRecovered(upload("recovered", "fixture", false));
        awaitEmptySpool();
    }

    @Test
    void frameworkErrorsKeepTheirHttpStatusWithoutLeakingInput() throws Exception {
        assertError(send(request("/api/missing").GET().build()), 404, "Not Found");
        var wrongMethod = send(request("/api/checks/dockerfile").GET().build());
        assertError(wrongMethod, 405, "Method Not Allowed");
        assertTrue(wrongMethod.headers().firstValue("Allow").orElseThrow().contains("POST"));
        assertError(send(request("/api/checks/dockerfile").header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("fixture")).build()), 415, "Unsupported Media Type");
        assertError(send(request("/api/checks/dockerfile").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"content\":invalid-fixture")).build()), 400, "Request failed");
    }

    @Test
    void servletUploadSizeLimitIsReportedAs413AndLeavesNoParts() throws Exception {
        assertError(send(upload("servlet-limit", "x".repeat(1_048_577), false)), 413, "Upload exceeds the server size limit");
        awaitEmptySpool();
        assertAcceptedWhenRecovered(upload("recovered", "fixture", false));
        awaitEmptySpool();
    }

    @Test
    void cleansTemporaryPartsAndRecoversAfterDownstreamFailure() throws Exception {
        doAnswer(call -> {
            assertFalse(parts().isEmpty(), "Failure fixture must have spooled before analysis");
            throw new IllegalStateException("Synthetic downstream failure");
        }).when(input).buildContext(anyList(), eq("fail"));
        assertError(send(upload("fail", "fixture", false)), 500, "Request failed");
        awaitEmptySpool();
        assertAcceptedWhenRecovered(upload("recovered", "fixture", false));
        awaitEmptySpool();
    }

    private HttpRequest upload(String name, String text, boolean holdCleanup) {
        String body = partStart() + text + "\r\n--" + BOUNDARY
                + "\r\nContent-Disposition: form-data; name=\"projectName\"\r\n\r\n" + name
                + "\r\n--" + BOUNDARY + "--\r\n";
        var builder = multipart(body);
        if (holdCleanup) builder.header("X-Hold-Cleanup", "yes");
        return builder.build();
    }

    private static String partStart() {
        return "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\"notes.txt\"\r\n"
                + "Content-Type: text/plain\r\n\r\n";
    }

    private HttpRequest.Builder multipart(String body) {
        return request("/api/projects/analyze/files").header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private HttpRequest missingBoundary() {
        return request("/api/projects/analyze/files").header("Content-Type", "multipart/form-data")
                .POST(HttpRequest.BodyPublishers.ofString("fixture")).build();
    }

    private HttpRequest website(String host) {
        return request("/api/checks/website").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"url\":\"https://" + host + "/\"}")).build();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(REQUEST_TIMEOUT);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void assertAcceptedWhenRecovered(HttpRequest request) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (true) {
            int status = send(request).statusCode();
            if (status != 503 || System.nanoTime() >= end) {
                assertEquals(200, status);
                return;
            }
            Thread.sleep(10);
        }
    }

    private static void assertError(HttpResponse<String> response, int status, String message) {
        assertEquals(status, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/json"));
        assertEquals("{\"error\":\"" + message + "\"}", response.body());
    }

    private static Set<Path> parts() throws Exception {
        try (var entries = Files.list(spool)) {
            return entries.collect(Collectors.toSet());
        }
    }

    private static void awaitEmptySpool() throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (!parts().isEmpty() && System.nanoTime() < end) Thread.sleep(10);
        assertTrue(parts().isEmpty(), "Temporary multipart parts remain after request cleanup");
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "Fixture did not reach expected lifecycle step");
    }

    static final class BlockingDns {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        InetAddress[] resolve(String host) throws UnknownHostException {
            if (host.equals("held.invalid")) {
                entered.countDown();
                try {
                    await(release);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new UnknownHostException("Fixture interrupted");
                }
            }
            return new InetAddress[]{WebsiteCheckDeadlineTest.publicAddress()};
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class NetworkFixtures {
        @Bean
        BlockingDns blockingDns() {
            return new BlockingDns();
        }

        @Bean
        @Primary
        WebsiteCheckService fixtureWebsiteService(BlockingDns dns) {
            var ok = new WebsiteHttpTransport.Response(200, HttpHeaders.of(Map.of(), (name, value) -> true));
            return new WebsiteCheckService((uri, ip, phase, deadline) -> ok, dns::resolve,
                    Duration.ofSeconds(8), Duration.ofSeconds(10), 1);
        }
    }
}
