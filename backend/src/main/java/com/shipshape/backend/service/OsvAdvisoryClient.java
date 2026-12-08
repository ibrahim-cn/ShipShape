package com.shipshape.backend.service;

import com.shipshape.backend.exception.BadRequestException;
import com.shipshape.backend.exception.RequestCapacityException;
import com.shipshape.backend.util.UrlValidator;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

@Component
final class OsvAdvisoryClient implements AutoCloseable {
    static final URI ENDPOINT = URI.create("https://api.osv.dev/v1/querybatch");
    static final int MAX_RESPONSE_BYTES = 256_000;
    static final int MAX_PACKAGES = 32;
    static final long MIN_TIMEOUT_MS = 100;
    static final long MAX_TIMEOUT_MS = 5_000;
    private static final int MAX_IDS_PER_PACKAGE = 32;
    private static final Pattern ID = Pattern.compile("[A-Z][A-Za-z0-9_-]{2,119}");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(StreamReadConstraints.builder().maxDocumentLength(MAX_RESPONSE_BYTES)
                            .maxNestingDepth(12).maxStringLength(2048).maxTokenCount(20_000).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final Transport transport;
    private final Duration timeout;
    private final ScheduledThreadPoolExecutor watchdog = new ScheduledThreadPoolExecutor(1, runnable -> {
        var thread = new Thread(runnable, "shipshape-osv-deadline");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicReference<WebsiteCheckDeadline> active = new AtomicReference<>();
    private volatile Long retryAfter;

    @Autowired
    OsvAdvisoryClient(@Value("${shipshape.advisories.timeout-ms:1500}") long timeoutMs) {
        this(timeoutDuration(timeoutMs));
    }

    private OsvAdvisoryClient(Duration timeout) {
        this(publicTransport(timeout), timeout);
    }

    OsvAdvisoryClient(Transport transport, Duration timeout) {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("OSV timeout must be positive");
        }
        this.transport = transport;
        this.timeout = timeout;
        watchdog.setRemoveOnCancelPolicy(true);
    }

    static Duration timeoutDuration(long timeoutMs) {
        if (timeoutMs < MIN_TIMEOUT_MS || timeoutMs > MAX_TIMEOUT_MS) {
            throw new IllegalArgumentException("shipshape.advisories.timeout-ms must be between "
                    + MIN_TIMEOUT_MS + " and " + MAX_TIMEOUT_MS);
        }
        return Duration.ofMillis(timeoutMs);
    }

    private static Transport publicTransport(Duration timeout) {
        var client = new PinnedWebsiteHttpTransport();
        return (request, deadline) -> {
            var resolved = InetAddress.getAllByName(ENDPOINT.getHost());
            if (resolved.length == 0) throw new IOException("Advisory DNS returned no address");
            Arrays.stream(resolved).forEach(UrlValidator::validateAddress);
            deadline.remainingNanos();
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            return client.queryOsv(resolved[0], request, timeout, deadline);
        };
    }

    Batch lookup(List<PackageVersion> packages) {
        if (packages.isEmpty() || packages.size() > MAX_PACKAGES) return new Batch(Outcome.LIMIT, List.of());
        if (Thread.currentThread().isInterrupted() || watchdog.isShutdown()) return new Batch(Outcome.UNAVAILABLE, List.of());
        Long until = retryAfter;
        if (until != null && until - System.nanoTime() > 0) return new Batch(Outcome.RATE_LIMIT, List.of());
        var deadline = new WebsiteCheckDeadline(timeout);
        if (!active.compareAndSet(null, deadline)) return new Batch(Outcome.BUSY, List.of());
        try {
            until = retryAfter;
            if (until != null && until - System.nanoTime() > 0) return new Batch(Outcome.RATE_LIMIT, List.of());
            var stop = watchdog.schedule(() -> {
                deadline.recordCancellation(WebsiteCheckDeadline.Cancellation.DEADLINE);
                deadline.closeSocket();
            }, timeout.toNanos(), TimeUnit.NANOSECONDS);
            try {
                var queries = packages.stream().map(p -> Map.of("package", Map.of("name", p.name(), "ecosystem", p.ecosystem()),
                        "version", p.version())).toList();
                var response = transport.call(JSON.writeValueAsBytes(Map.of("queries", queries)), deadline);
                deadline.remainingNanos();
                if (Thread.currentThread().isInterrupted()) return new Batch(Outcome.UNAVAILABLE, List.of());
                if (response.status() == 429) {
                    retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                    return new Batch(Outcome.RATE_LIMIT, List.of());
                }
                if (response.status() != 200) return new Batch(Outcome.UNAVAILABLE, List.of());
                if (response.body().length > MAX_RESPONSE_BYTES) return new Batch(Outcome.LIMIT, List.of());
                var batch = decode(response.body(), packages.size());
                deadline.remainingNanos();
                return batch;
            } finally {
                stop.cancel(false);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Batch(Outcome.UNAVAILABLE, List.of());
        } catch (IOException | BadRequestException | RequestCapacityException | RejectedExecutionException ex) {
            return new Batch(deadline.cancellation() == WebsiteCheckDeadline.Cancellation.DEADLINE
                    ? Outcome.TIMEOUT : Outcome.UNAVAILABLE, List.of());
        } finally {
            deadline.closeSocket();
            // Keep admission held until the synchronous transport and any DNS work have actually exited.
            active.compareAndSet(deadline, null);
        }
    }

    private static Batch decode(byte[] document, int expected) {
        try {
            JsonNode root = JSON.readTree(document);
            if (!root.isObject() || root.size() != 1) return new Batch(Outcome.INVALID, List.of());
            JsonNode results = root.path("results");
            if (!results.isArray() || results.size() != expected) return new Batch(Outcome.INVALID, List.of());
            List<Matches> matches = new ArrayList<>();
            for (JsonNode entry : results) {
                if (!entry.isObject()) return new Batch(Outcome.INVALID, List.of());
                var vulnerabilities = entry.get("vulns");
                var next = entry.get("next_page_token");
                if ((vulnerabilities != null && !vulnerabilities.isArray()) || (next != null && !next.isTextual())
                        || entry.size() != (vulnerabilities == null ? 0 : 1) + (next == null ? 0 : 1)) {
                    return new Batch(Outcome.INVALID, List.of());
                }
                // Validate every record before treating a package as checked. Bound reported matches.
                var ids = new TreeSet<String>();
                boolean complete = next == null || next.asString().isEmpty();
                if (vulnerabilities != null) {
                    for (JsonNode advisory : vulnerabilities) {
                        var id = advisory.path("id");
                        if (!id.isTextual() || !ID.matcher(id.asString()).matches()) return new Batch(Outcome.INVALID, List.of());
                        if (ids.size() == MAX_IDS_PER_PACKAGE && !ids.contains(id.asString())) complete = false;
                        else ids.add(id.asString());
                    }
                }
                matches.add(new Matches(List.copyOf(ids), complete));
            }
            return new Batch(Outcome.OK, List.copyOf(matches));
        } catch (RuntimeException ex) {
            return new Batch(Outcome.INVALID, List.of());
        }
    }

    @Override @PreDestroy public void close() {
        watchdog.shutdownNow();
        var deadline = active.get();
        if (deadline != null) {
            deadline.recordCancellation(WebsiteCheckDeadline.Cancellation.SHUTDOWN);
            deadline.closeSocket();
        }
    }

    enum Outcome { OK, UNAVAILABLE, TIMEOUT, RATE_LIMIT, BUSY, INVALID, LIMIT }
    record PackageVersion(String ecosystem, String name, String version) { }
    record Matches(List<String> advisoryIds, boolean complete) { }
    record Batch(Outcome outcome, List<Matches> matches) { }
    record WireResult(int status, byte[] body) { }
    @FunctionalInterface interface Transport {
        WireResult call(byte[] payload, WebsiteCheckDeadline deadline) throws IOException, InterruptedException;
    }
}
