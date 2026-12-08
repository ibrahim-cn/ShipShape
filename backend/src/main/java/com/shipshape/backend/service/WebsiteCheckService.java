package com.shipshape.backend.service;

import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.HeaderCheckResult;
import com.shipshape.backend.dto.WebsiteCheckResponse;
import com.shipshape.backend.exception.BadRequestException;
import com.shipshape.backend.exception.RequestCapacityException;
import com.shipshape.backend.service.WebsiteCheckDeadline.Cancellation;
import com.shipshape.backend.util.UrlValidator;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class WebsiteCheckService implements AutoCloseable {

    private static final int MAX_REDIRECTS = 5;
    private static final int DEFAULT_CONCURRENCY = 4;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
    private static final Pattern HSTS_MAX_AGE = Pattern.compile("(?:^|;)\\s*max-age\\s*=\\s*(\\d+)", Pattern.CASE_INSENSITIVE);

    private final WebsiteHttpTransport transport;
    private final DnsResolver dnsResolver;
    private final Duration requestTimeout;
    private final Duration totalDeadline;
    private final ThreadPoolExecutor workers;
    private final Set<CheckTask> active = ConcurrentHashMap.newKeySet();

    interface DnsResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    public WebsiteCheckService() {
        this(DEFAULT_CONCURRENCY);
    }

    @Autowired
    public WebsiteCheckService(@Value("${shipshape.limits.website-concurrency:" + DEFAULT_CONCURRENCY + "}") int concurrency) {
        this(new PinnedWebsiteHttpTransport(), InetAddress::getAllByName, REQUEST_TIMEOUT, Duration.ofSeconds(10), concurrency);
    }

    WebsiteCheckService(WebsiteHttpTransport transport, DnsResolver dnsResolver) {
        this(transport, dnsResolver, REQUEST_TIMEOUT, Duration.ofSeconds(10));
    }

    WebsiteCheckService(WebsiteHttpTransport transport, DnsResolver dnsResolver, Duration requestTimeout, Duration totalDeadline) {
        this(transport, dnsResolver, requestTimeout, totalDeadline, DEFAULT_CONCURRENCY);
    }

    WebsiteCheckService(WebsiteHttpTransport transport, DnsResolver dnsResolver, Duration requestTimeout,
                        Duration totalDeadline, int concurrency) {
        this.transport = transport;
        this.dnsResolver = dnsResolver;
        this.requestTimeout = requestTimeout;
        this.totalDeadline = totalDeadline;
        workers = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "shipshape-website-check");
            // A native resolver that ignores interruption must not hold up JVM shutdown.
            thread.setDaemon(true);
            return thread;
        });
    }

    public WebsiteCheckResponse check(String url) {
        if (Thread.currentThread().isInterrupted()) {
            throw new BadRequestException("Request failed");
        }
        var deadline = new WebsiteCheckDeadline(totalDeadline);
        var task = new CheckTask(deadline, new FutureTask<>(() -> checkWithinDeadline(url, deadline)));
        submit(task);
        try {
            WebsiteCheckResponse response = task.future().get(deadline.remainingNanos(), TimeUnit.NANOSECONDS);
            deadline.remainingNanos();
            return response;
        } catch (TimeoutException ex) {
            throw deadline.recordCancellation(Cancellation.DEADLINE).failure();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw deadline.recordCancellation(Cancellation.INTERRUPTED).failure();
        } catch (CancellationException ex) {
            // The reason is published before the future can be cancelled.
            throw deadline.cancellation().failure();
        } catch (ExecutionException ex) {
            deadline.remainingNanos();
            if (ex.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new BadRequestException("Request failed");
        } finally {
            if (deadline.cancellation() != null) {
                task.abort();
            }
        }
    }

    private synchronized void submit(CheckTask task) {
        if (workers.isShutdown()) {
            throw Cancellation.SHUTDOWN.failure();
        }
        active.add(task);
        try {
            workers.execute(() -> {
                try {
                    task.future().run();
                } finally {
                    // A cancelled future may still be running in DNS. Only the worker releases its slot.
                    active.remove(task);
                }
            });
        } catch (RejectedExecutionException ex) {
            active.remove(task);
            throw new RequestCapacityException("Website check capacity exceeded");
        }
    }

    @PreDestroy
    @Override
    public void close() {
        List<CheckTask> closing;
        synchronized (this) {
            if (workers.isShutdown()) {
                return;
            }
            workers.shutdown();
            closing = List.copyOf(active);
            // Publish the reason before any socket abort or worker interruption can complete a future.
            closing.forEach(task -> task.deadline().recordCancellation(Cancellation.SHUTDOWN));
        }
        closing.forEach(CheckTask::abort);
        workers.shutdownNow();
    }

    private record CheckTask(WebsiteCheckDeadline deadline, FutureTask<WebsiteCheckResponse> future) {
        void abort() {
            deadline.closeSocket();
            future.cancel(true);
        }
    }

    private WebsiteCheckResponse checkWithinDeadline(String url, WebsiteCheckDeadline deadline) {
        WebsiteCheckResponse response = new WebsiteCheckResponse();
        response.setUrl(url);

        URI currentUri = UrlValidator.parseHttpUri(url);

        response.setSubmittedUrlScheme(currentUri.getScheme());
        response.setFinalUrlScheme(currentUri.getScheme());
        response.setHttpsEnabled("https".equalsIgnoreCase(currentUri.getScheme()));

        boolean reachable = false;
        Integer httpStatusCode = null;
        HttpHeaders lastHeaders = null;
        Set<String> visited = new HashSet<>();

        try {
            for (int redirects = 0; ; redirects++) {
                if (!visited.add(currentUri.toString())) {
                    throw new BadRequestException("Redirect loop detected");
                }
                // DNS can consume part of the budget; check it again before opening the connection.
                deadline.remainingNanos();
                InetAddress destination = resolveDestination(currentUri);
                WebsiteHttpTransport.Response httpResponse = transport.get(currentUri, destination, deadline.cappedBy(requestTimeout), deadline);
                deadline.remainingNanos();

                httpStatusCode = httpResponse.statusCode();
                lastHeaders = httpResponse.headers();
                reachable = true;

                String location = lastHeaders.firstValue("Location").orElse(null);
                if (!isRedirect(httpStatusCode) || location == null || location.isEmpty()) {
                    break;
                }
                if (redirects == MAX_REDIRECTS) {
                    throw new BadRequestException("Too many redirects");
                }
                currentUri = UrlValidator.parseHttpUri(resolveRedirect(currentUri, location).toString());
            }
        } catch (SocketTimeoutException ex) {
            throw new BadRequestException("Request timed out");
        } catch (IOException ex) {
            throw new BadRequestException("Request failed");
        }

        response.setReachable(reachable);
        response.setHttpStatusCode(httpStatusCode);
        response.setFinalUrlScheme(currentUri.getScheme());
        response.setHttpsEnabled("https".equalsIgnoreCase(currentUri.getScheme()));
        response.setResponseTimeMs(TimeUnit.NANOSECONDS.toMillis(deadline.elapsedNanos()));

        // Check security headers
        List<HeaderCheckResult> headerResults = new ArrayList<>();
        if (lastHeaders != null) {
            headerResults.add(checkHeader(lastHeaders, "Strict-Transport-Security"));
            headerResults.add(checkHeader(lastHeaders, "Content-Security-Policy"));
            headerResults.add(checkHeader(lastHeaders, "X-Content-Type-Options"));
        } else {
            headerResults.add(new HeaderCheckResult("Strict-Transport-Security", false, null));
            headerResults.add(new HeaderCheckResult("Content-Security-Policy", false, null));
            headerResults.add(new HeaderCheckResult("X-Content-Type-Options", false, null));
        }
        response.setSecurityHeaders(headerResults);

        // Build findings and overall status
        List<Finding> findings = new ArrayList<>();
        if (!reachable) {
            findings.add(new Finding("Reachability", "FAIL",
                    "The website did not respond successfully or was unreachable.",
                    "Verify the URL is correct and the server is accessible from public networks."));
        } else {
            findings.add(new Finding("Reachability", "PASS",
                    "The website responded with an HTTP response.",
                    "No action required for network reachability."));
        }

        if (httpStatusCode != null && httpStatusCode >= 400) {
            findings.add(new Finding("HTTP Status", "FAIL",
                    "The server responded with unsuccessful HTTP status " + httpStatusCode + ".",
                    "Investigate the application or deployment configuration returning this status."));
        } else if (httpStatusCode != null && httpStatusCode >= 300) {
            findings.add(new Finding("HTTP Status", "WARNING",
                    "The check ended with redirect status " + httpStatusCode + " without a usable destination.",
                    "Verify that the redirect target is valid and reachable."));
        }

        if (response.isHttpsEnabled()) {
            findings.add(new Finding("HTTPS", "PASS",
                    "The final connection uses HTTPS.",
                    "No action required."));
        } else {
            findings.add(new Finding("HTTPS", "FAIL",
                    "The final connection does not use HTTPS.",
                    "Use HTTPS for the submitted URL and every redirect target."));
        }

        // Response time finding
        if (response.getResponseTimeMs() != null) {
            if (response.getResponseTimeMs() <= 2000) {
                findings.add(new Finding("Response Time", "PASS",
                        "Response time is within acceptable range.",
                        "No action required."));
            } else if (response.getResponseTimeMs() <= 5000) {
                findings.add(new Finding("Response Time", "WARNING",
                        "Response time is slower than expected.",
                        "Consider optimizing server performance or caching."));
            } else {
                findings.add(new Finding("Response Time", "WARNING",
                        "Response time is high.",
                        "Investigate network latency or server performance issues."));
            }
        } else {
            findings.add(new Finding("Response Time", "WARNING",
                    "Response time could not be measured reliably.",
                    "Check connectivity and timeouts."));
        }

        // Headers
        for (HeaderCheckResult h : headerResults) {
            if (!h.isPresent()) {
                findings.add(new Finding(h.getHeaderName(), "WARNING",
                        h.getHeaderName() + " header is missing.",
                        "Consider adding this security header for better protection."));
                continue;
            }
            String misconfiguration = headerMisconfiguration(h);
            if (misconfiguration != null) {
                findings.add(new Finding(h.getHeaderName(), "WARNING",
                        h.getHeaderName() + " header is present but " + misconfiguration + ".",
                        "Review the header value and update it to a safe configuration."));
            } else {
                findings.add(new Finding(h.getHeaderName(), "PASS",
                        h.getHeaderName() + " header is present with an acceptable basic value.",
                        "No action required for the checked value."));
            }
        }

        response.setFindings(findings);

        // Compute overall status
        String overall = computeOverall(findings);
        response.setOverallStatus(overall);

        return response;
    }

    private String headerMisconfiguration(HeaderCheckResult header) {
        String value = header.getValue() == null ? "" : header.getValue().trim();
        if ("Strict-Transport-Security".equalsIgnoreCase(header.getHeaderName())) {
            Matcher matcher = HSTS_MAX_AGE.matcher(value);
            if (!matcher.find()) {
                return "has no readable max-age directive";
            }
            try {
                if (Long.parseLong(matcher.group(1)) <= 0) {
                    return "has a zero max-age";
                }
            } catch (NumberFormatException ex) {
                return "has an invalid max-age";
            }
            return null;
        }
        if ("X-Content-Type-Options".equalsIgnoreCase(header.getHeaderName())) {
            return "nosniff".equalsIgnoreCase(value) ? null : "has an unrecognized value";
        }
        if ("Content-Security-Policy".equalsIgnoreCase(header.getHeaderName())) {
            return value.isEmpty() || value.replace(";", "").trim().isEmpty()
                    ? "has an empty or malformed policy" : null;
        }
        return null;
    }

    private InetAddress resolveDestination(URI uri) {
        InetAddress[] answers;
        try {
            answers = dnsResolver.resolve(uri.getHost());
        } catch (UnknownHostException | SecurityException ex) {
            throw new BadRequestException("Host not allowed");
        }
        if (answers == null || answers.length == 0) {
            throw new BadRequestException("Host not allowed");
        }
        // Reject a mixed result before any connection, then pin this hop to the first vetted address.
        InetAddress[] snapshot = answers.clone();
        for (InetAddress address : snapshot) {
            UrlValidator.validateAddress(address);
        }
        return snapshot[0];
    }

    private boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303 || statusCode == 307 || statusCode == 308;
    }

    private URI resolveRedirect(URI base, String location) {
        try {
            URI locUri = new URI(location);
            if (locUri.isAbsolute()) {
                return locUri;
            }
            if (locUri.getRawAuthority() == null && locUri.getRawPath().isEmpty() && locUri.getRawQuery() != null) {
                // URI.resolve merges query-only references with the parent directory; HTTP retains the full path.
                return new URI(base.getScheme() + "://" + base.getRawAuthority() + base.getRawPath() + "?" + locUri.getRawQuery()
                        + (locUri.getRawFragment() == null ? "" : "#" + locUri.getRawFragment()));
            }
            return base.resolve(locUri);
        } catch (URISyntaxException e) {
            throw new BadRequestException("Invalid redirect location");
        }
    }

    private HeaderCheckResult checkHeader(HttpHeaders headers, String name) {
        if (headers == null) {
            return new HeaderCheckResult(name, false, null);
        }
        List<String> values = headers.allValues(name);
        if (values == null || values.isEmpty()) {
            // try case-insensitive not directly available, but HttpHeaders is case-insensitive
            // also check firstValue
            if (headers.firstValue(name).isPresent()) {
                String v = headers.firstValue(name).get();
                return new HeaderCheckResult(name, true, v);
            }
            return new HeaderCheckResult(name, false, null);
        }
        return new HeaderCheckResult(name, true, values.get(0));
    }

    private String computeOverall(List<Finding> findings) {
        boolean hasFail = false;
        boolean hasWarning = false;
        for (Finding f : findings) {
            if ("FAIL".equalsIgnoreCase(f.getStatus())) {
                hasFail = true;
            } else if ("WARNING".equalsIgnoreCase(f.getStatus())) {
                hasWarning = true;
            }
        }
        if (hasFail) {
            return "FAIL";
        }
        if (hasWarning) {
            return "WARNING";
        }
        return "PASS";
    }
}
