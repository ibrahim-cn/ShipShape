package com.shipshape.backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OsvAdvisoryClientTest {
    private static final OsvAdvisoryClient.PackageVersion PACKAGE = new OsvAdvisoryClient.PackageVersion("npm", "react", "19.0.0");

    @Test
    void configuredTimeoutIsBoundedAndDefaultsWithinTheAnalyzerBudget() {
        assertEquals(Duration.ofMillis(1500), OsvAdvisoryClient.timeoutDuration(1500));
        assertEquals(Duration.ofMillis(100), OsvAdvisoryClient.timeoutDuration(100));
        assertEquals(Duration.ofMillis(5000), OsvAdvisoryClient.timeoutDuration(5000));
        assertThrows(IllegalArgumentException.class, () -> OsvAdvisoryClient.timeoutDuration(99));
        assertThrows(IllegalArgumentException.class, () -> OsvAdvisoryClient.timeoutDuration(5001));
    }

    @Test
    void rejectsNonPositiveTimeoutsAndEmptyOrOversizedBatchesBeforeDispatch() {
        assertThrows(IllegalArgumentException.class,
                () -> new OsvAdvisoryClient((request, deadline) -> null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new OsvAdvisoryClient((request, deadline) -> null, Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new OsvAdvisoryClient((request, deadline) -> null, Duration.ofMillis(-1)));
        var calls = new AtomicInteger();
        try (var client = new OsvAdvisoryClient((request, deadline) -> {
            calls.incrementAndGet();
            return result(200, "{\"results\":[]}");
        }, Duration.ofSeconds(1))) {
            assertEquals(OsvAdvisoryClient.Outcome.LIMIT, client.lookup(List.of()).outcome());
            assertEquals(OsvAdvisoryClient.Outcome.LIMIT,
                    client.lookup(java.util.Collections.nCopies(OsvAdvisoryClient.MAX_PACKAGES + 1, PACKAGE)).outcome());
            assertEquals(0, calls.get());
        }
    }

    @Test
    void closedClientDoesNotDispatch() {
        var client = new OsvAdvisoryClient((request, deadline) -> fail("Closed client must not dispatch"),
                Duration.ofSeconds(1));
        client.close();
        assertEquals(OsvAdvisoryClient.Outcome.UNAVAILABLE, client.lookup(List.of(PACKAGE)).outcome());
    }

    @Test
    void acceptsOrderedBatchesAndDeduplicatesIdsWithoutInferringSeverityOrFix() {
        var raw = result(200, """
                {"results":[{"vulns":[{"id":"TEST-ADVISORY-B"},{"id":"TEST-ADVISORY-A"},{"id":"TEST-ADVISORY-A"}]},{}]}
                """);
        try (var client = new OsvAdvisoryClient((request, deadline) -> raw, Duration.ofSeconds(1))) {
            var data = client.lookup(List.of(PACKAGE, new OsvAdvisoryClient.PackageVersion("Maven", "a:b", "1.2.3")));
            assertEquals(OsvAdvisoryClient.Outcome.OK, data.outcome());
            assertEquals(List.of("TEST-ADVISORY-A", "TEST-ADVISORY-B"), data.matches().get(0).advisoryIds());
            assertTrue(data.matches().get(1).complete());
            assertTrue(data.matches().get(1).advisoryIds().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"results\":[]}", "{\"results\":[null]}", "{\"results\":[{\"error\":true}]}",
            "{\"results\":[{\"vulns\":[{\"id\":\"bad id\"}]}]}", "{\"results\":[{}],\"results\":[{}]}", "{\"results\":[{}]} {}"})
    void malformedOrMismatchedResponsesCannotBecomeCleanResults(String body) {
        try (var client = new OsvAdvisoryClient((request, deadline) -> result(200, body), Duration.ofSeconds(1))) {
            assertEquals(OsvAdvisoryClient.Outcome.INVALID, client.lookup(List.of(PACKAGE)).outcome());
        }
    }

    @Test
    void rateLimitingSuppressesImmediateFutureLookups() {
        var calls = new AtomicInteger();
        try (var client = new OsvAdvisoryClient((request, deadline) -> {
            calls.incrementAndGet();
            return result(429, "");
        }, Duration.ofSeconds(1))) {
            assertEquals(OsvAdvisoryClient.Outcome.RATE_LIMIT, client.lookup(List.of(PACKAGE)).outcome());
            assertEquals(OsvAdvisoryClient.Outcome.RATE_LIMIT, client.lookup(List.of(PACKAGE)).outcome());
            assertEquals(1, calls.get());
        }
    }

    @Test
    void responseBytesAndPaginationRemainBounded() {
        try (var client = new OsvAdvisoryClient((request, deadline) -> result(200, "x".repeat(256_001)), Duration.ofSeconds(1))) {
            assertEquals(OsvAdvisoryClient.Outcome.LIMIT, client.lookup(List.of(PACKAGE)).outcome());
        }
        try (var client = new OsvAdvisoryClient((request, deadline) -> result(200, "{\"results\":[{\"next_page_token\":\"next\"}]}"),
                Duration.ofSeconds(1))) {
            assertFalse(client.lookup(List.of(PACKAGE)).matches().get(0).complete());
        }
    }

    @Test
    void closesDeadlineSocketAndHoldsAdmissionUntilTheCallActuallyExits() throws Exception {
        var attached = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try (var client = new OsvAdvisoryClient((request, deadline) -> {
            deadline.attach(new Socket() {
                @Override public void close() { closed.countDown(); }
            });
            attached.countDown();
            assertTrue(finish.await(3, TimeUnit.SECONDS));
            return result(200, "{\"results\":[{}]}");
        }, Duration.ofMillis(250))) {
            var lookup = executor.submit(() -> client.lookup(List.of(PACKAGE)));
            assertTrue(attached.await(2, TimeUnit.SECONDS));
            assertTrue(closed.await(2, TimeUnit.SECONDS));
            assertEquals(OsvAdvisoryClient.Outcome.BUSY, client.lookup(List.of(PACKAGE)).outcome());
            finish.countDown();
            assertEquals(OsvAdvisoryClient.Outcome.TIMEOUT, lookup.get(2, TimeUnit.SECONDS).outcome());
        } finally {
            finish.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void anInterruptedCallerDoesNotDispatch() {
        try (var client = new OsvAdvisoryClient((request, deadline) -> fail("Interrupted work must not start"), Duration.ofSeconds(1))) {
            Thread.currentThread().interrupt();
            try {
                assertEquals(OsvAdvisoryClient.Outcome.UNAVAILABLE, client.lookup(List.of(PACKAGE)).outcome());
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        }
    }

    private static OsvAdvisoryClient.WireResult result(int status, String body) {
        return new OsvAdvisoryClient.WireResult(status, body.getBytes(StandardCharsets.UTF_8));
    }
}
