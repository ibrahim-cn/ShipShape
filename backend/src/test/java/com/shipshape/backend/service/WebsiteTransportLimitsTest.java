package com.shipshape.backend.service;

import com.shipshape.backend.exception.BadRequestException;
import com.shipshape.backend.exception.RequestCapacityException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.SSLContext;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebsiteTransportLimitsTest {
    private static final Duration LIMIT = Duration.ofSeconds(3);

    @Test
    void connectionUsesThePinnedAddressAndConnectLimitThenClosesOnTimeout() throws Exception {
        InetAddress approved = WebsiteCheckDeadlineTest.publicAddress();
        AtomicInteger connectLimit = new AtomicInteger();
        AtomicReference<SocketAddress> target = new AtomicReference<>();
        try (Socket fixture = new Socket(Proxy.NO_PROXY) {
            @Override
            public void connect(SocketAddress address, int timeout) throws IOException {
                target.set(address);
                connectLimit.set(timeout);
                throw new SocketTimeoutException("Simulated TCP timeout");
            }
        }) {
            var transport = new PinnedWebsiteHttpTransport(SSLContext.getDefault(), () -> fixture);
            assertThrows(SocketTimeoutException.class, () -> transport.get(URI.create("http://website.invalid/"),
                    approved, Duration.ofSeconds(8), new WebsiteCheckDeadline(Duration.ofSeconds(10))));
            assertEquals(new InetSocketAddress(approved, 80), target.get());
            assertEquals(5000, connectLimit.get());
            assertTrue(fixture.isClosed());
        }
    }

    @Test
    void stalledTlsHandshakeTimesOutAndClosesTheSocket() throws Exception {
        try (var fixture = new Fixture(socket -> {
            assertTrue(socket.getInputStream().read() >= 0);
            try {
                while (socket.getInputStream().read() >= 0) {
                    // Observe only fixture handshake bytes until the client aborts.
                }
            } catch (SocketException ex) {
                if (!isPeerReset(ex)) throw ex;
            }
        })) {
            long started = System.nanoTime();
            assertThrows(SocketTimeoutException.class, () -> new PinnedWebsiteHttpTransport().get(
                    fixture.uri("https"), fixture.address(), Duration.ofMillis(200), new WebsiteCheckDeadline(LIMIT)));
            reportElapsed("Stalled TLS", started);
            fixture.awaitCompletion();
        }
    }

    @Test
    void stalledHeadersAreCancelledAndThePeerObservesSocketClosure() throws Exception {
        try (var fixture = new Fixture(socket -> {
            readGet(socket);
            assertPeerClosed(socket);
        }); var service = checkFixture(fixture, Duration.ofMillis(500))) {
            long started = System.nanoTime();
            var failure = assertThrows(BadRequestException.class, () -> service.check(fixture.uri("http").toString()));
            assertTrue(failure.getMessage().startsWith("Request ")
                    && (failure.getMessage().contains("timed out") || failure.getMessage().contains("deadline")));
            reportElapsed("Stalled headers", started);
            fixture.awaitCompletion();
        }
    }

    @Test
    void progressingHeadersStillExpireAtTheAbsoluteDeadline() throws Exception {
        var progress = new AtomicInteger();
        try (var fixture = new Fixture(socket -> {
            readGet(socket);
            write(socket, "HTTP/1.1 200 OK\r\nX-Fixture: ");
            for (int i = 0; i < 70; i++) {
                try {
                    write(socket, "x");
                    progress.incrementAndGet();
                } catch (IOException closedByClient) {
                    return;
                }
                Thread.sleep(20);
            }
            throw new AssertionError("Client did not close its timed-out connection");
        }); var service = checkFixture(fixture, Duration.ofMillis(500))) {
            long started = System.nanoTime();
            assertEquals("Request exceeded total deadline", assertThrows(BadRequestException.class,
                    () -> service.check(fixture.uri("http").toString())).getMessage());
            reportElapsed("Progressing headers", started);
            fixture.awaitCompletion();
            assertTrue(progress.get() > 1, "Fixture must make progress before cancellation");
        }
    }

    @Test
    void returnsRequiredHeadersAndClosesWithoutWaitingForTheBody() throws Exception {
        try (var fixture = new Fixture(socket -> {
            readGet(socket);
            write(socket, "HTTP/1.1 200 OK\r\nContent-Length: 1000000\r\n"
                    + "X-Content-Type-Options: nosniff\r\nX-Fixture: unused\r\n\r\n");
            assertPeerClosed(socket);
        })) {
            long started = System.nanoTime();
            var result = get(fixture);
            assertEquals(200, result.statusCode());
            assertEquals("nosniff", result.headers().firstValue("X-Content-Type-Options").orElseThrow());
            assertFalse(result.headers().firstValue("X-Fixture").isPresent());
            reportElapsed("Headers without body", started);
            fixture.awaitCompletion();
        }
    }

    @ParameterizedTest
    @CsvSource({"8190,true", "8191,false"})
    void retainsTheHeaderLineBoundaryIncludingTheCarriageReturn(int characters, boolean accepted) throws Exception {
        String prefix = "X-Fixture: ";
        checkHeaderBoundary(prefix + "x".repeat(characters - prefix.length()) + "\r\n", accepted);
    }

    @ParameterizedTest
    @CsvSource({"99,true", "100,false"})
    void retainsTheHeaderCountBoundary(int count, boolean accepted) throws Exception {
        checkHeaderBoundary("X-Fixture: value\r\n".repeat(count), accepted);
    }

    @Test
    void malformedUpstreamResponseProducesASanitizedError() throws Exception {
        try (var fixture = new Fixture(socket -> {
            readGet(socket);
            write(socket, "fixture-invalid-status\r\n\r\n");
        }); var service = checkFixture(fixture, LIMIT)) {
            assertEquals("Request failed", assertThrows(BadRequestException.class,
                    () -> service.check(fixture.uri("http").toString())).getMessage());
            fixture.awaitCompletion();
        }
    }

    @Test
    void shutdownAbortsAnInProgressTcpConnect() throws Exception {
        var connecting = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        var connectReturned = new CountDownLatch(1);
        var approved = WebsiteCheckDeadlineTest.publicAddress();
        try (Socket fixture = new Socket(Proxy.NO_PROXY) {
            @Override
            public void connect(SocketAddress address, int timeout) throws IOException {
                connecting.countDown();
                try {
                    await(closed);
                    throw new SocketException("Controlled connect aborted");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Controlled connect interrupted", ex);
                } finally {
                    connectReturned.countDown();
                }
            }

            @Override
            public void close() throws IOException {
                super.close();
                closed.countDown();
            }
        }; var service = new WebsiteCheckService(new PinnedWebsiteHttpTransport(SSLContext.getDefault(), () -> fixture),
                host -> new InetAddress[]{approved})) {
            var caller = CompletableFuture.supplyAsync(() -> assertUnavailable(service, URI.create("http://website.invalid/")));
            await(connecting);
            service.close();
            assertEquals("Website check service unavailable", caller.get(2, TimeUnit.SECONDS));
            await(connectReturned);
            assertTrue(fixture.isClosed());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"http", "https"})
    void shutdownAbortsStalledHttpHeadersAndTlsHandshake(String scheme) throws Exception {
        var exchanging = new CountDownLatch(1);
        try (var fixture = new Fixture(socket -> {
            if (scheme.equals("http")) {
                readGet(socket);
                exchanging.countDown();
                assertPeerClosed(socket);
            } else {
                // The TLS fixture observes the client handshake but never responds to it.
                assertTrue(socket.getInputStream().read() >= 0);
                exchanging.countDown();
                try {
                    while (socket.getInputStream().read() >= 0) { /* Read fixture handshake until socket closure. */ }
                } catch (SocketException ex) {
                    if (!isPeerReset(ex)) throw ex;
                }
            }
        }); var service = checkFixture(fixture, Duration.ofSeconds(10))) {
            var caller = CompletableFuture.supplyAsync(() -> assertUnavailable(service, fixture.uri(scheme)));
            await(exchanging);
            service.close();
            assertEquals("Website check service unavailable", caller.get(2, TimeUnit.SECONDS));
            fixture.awaitCompletion();
        }
    }

    private static String assertUnavailable(WebsiteCheckService service, URI uri) {
        return assertThrows(RequestCapacityException.class, () -> service.check(uri.toString())).getMessage();
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(2, TimeUnit.SECONDS), "Fixture did not reach the expected stage");
    }

    private static void checkHeaderBoundary(String headers, boolean accepted) throws Exception {
        try (var fixture = new Fixture(socket -> {
            readGet(socket);
            write(socket, "HTTP/1.1 200 OK\r\n" + headers + "\r\n");
        })) {
            if (accepted) {
                assertEquals(200, get(fixture).statusCode());
            } else {
                assertThrows(IOException.class, () -> get(fixture));
            }
            fixture.awaitCompletion();
        }
    }

    private static WebsiteHttpTransport.Response get(Fixture fixture) throws IOException {
        return new PinnedWebsiteHttpTransport().get(fixture.uri("http"), fixture.address(), LIMIT,
                new WebsiteCheckDeadline(LIMIT));
    }

    private static WebsiteCheckService checkFixture(Fixture fixture, Duration deadline) {
        var transport = new PinnedWebsiteHttpTransport();
        // Only the test transport uses loopback. Production URL policy still rejects it.
        return new WebsiteCheckService((uri, ip, phase, budget) -> transport.get(uri, fixture.address(), phase, budget),
                host -> new InetAddress[]{WebsiteCheckDeadlineTest.publicAddress()}, LIMIT, deadline, 1);
    }

    private static void readGet(Socket socket) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        assertEquals("GET / HTTP/1.1", reader.readLine());
        for (String line; (line = reader.readLine()) != null; ) {
            if (line.isEmpty()) return;
        }
        throw new IOException("Incomplete fixture request");
    }

    private static void write(Socket socket, String text) throws IOException {
        var stream = socket.getOutputStream();
        stream.write(text.getBytes(StandardCharsets.US_ASCII));
        stream.flush();
    }

    private static void assertPeerClosed(Socket socket) throws IOException {
        try {
            assertEquals(-1, socket.getInputStream().read());
        } catch (SocketException ex) {
            // An immediate abort can reach the peer as a reset instead of orderly EOF.
            if (!isPeerReset(ex)) throw ex;
        }
    }

    private static boolean isPeerReset(SocketException ex) {
        String message = String.valueOf(ex.getMessage()).toLowerCase(Locale.ROOT);
        return message.contains("reset") || message.contains("forcibly closed");
    }

    private static void reportElapsed(String scenario, long started) {
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertTrue(elapsed < 2000, "Unbounded wait: " + elapsed + " ms");
        System.out.println(scenario + " returned after " + elapsed + " ms");
    }

    @FunctionalInterface
    private interface Exchange {
        void run(Socket socket) throws Exception;
    }

    private static final class Fixture implements AutoCloseable {
        private final InetAddress address = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        private final ServerSocket server = new ServerSocket(0, 1, address);
        private final AtomicReference<Socket> accepted = new AtomicReference<>();
        private final FutureTask<Void> completion;
        private final Thread thread;

        Fixture(Exchange exchange) throws IOException {
            completion = new FutureTask<>(() -> {
                try (Socket socket = server.accept()) {
                    accepted.set(socket);
                    socket.setSoTimeout(3000);
                    exchange.run(socket);
                }
                return null;
            });
            thread = new Thread(completion, "local-website-fixture");
            thread.setDaemon(true);
            thread.start();
        }

        InetAddress address() { return address; }

        URI uri(String scheme) {
            return URI.create(scheme + "://website.invalid:" + server.getLocalPort() + "/");
        }

        void awaitCompletion() throws Exception {
            completion.get(3, TimeUnit.SECONDS);
        }

        @Override
        public void close() throws Exception {
            server.close();
            if (accepted.get() != null) accepted.get().close();
            thread.join(1000);
        }
    }
}
