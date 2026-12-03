package com.shipshape.backend.service;

import com.shipshape.backend.exception.BadRequestException;
import com.shipshape.backend.exception.GlobalExceptionHandler;
import com.shipshape.backend.exception.RequestCapacityException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebsiteCheckDeadlineTest {
    private static final String URL = "https://website.invalid/";
    private static final Duration PHASE_LIMIT = Duration.ofSeconds(8);
    private static final WebsiteHttpTransport.Response OK = response(200, Map.of());

    @Test
    void nonInterruptibleDnsTimesOutWithoutFreeingCapacityOrDialingTheLateAnswer() throws Exception {
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempted = new AtomicInteger();
        var approved = publicAddress();
        try (var service = new WebsiteCheckService((uri, ip, timeout, deadline) -> {
            if (uri.getPath().equals("/")) attempted.incrementAndGet();
            return OK;
        }, host -> {
            if (host.equals("website.invalid")) {
                entered.countDown();
                waitIgnoringInterrupts(release, interrupted);
            }
            return new InetAddress[]{approved};
        }, PHASE_LIMIT, Duration.ofMillis(500), 1)) {
            try {
                long started = System.nanoTime();
                assertDeadline(() -> service.check(URL));
                reportElapsed("Blocked DNS", started);
                assertEquals(0, entered.getCount());
                assertTrue(interrupted.await(2, TimeUnit.SECONDS));
                assertThrows(RequestCapacityException.class, () -> service.check("https://recovery.invalid/next"));
                assertEquals(0, attempted.get());
            } finally {
                release.countDown();
            }
            awaitRecovery(service);
            assertEquals(0, attempted.get());
        }
    }

    @Test
    void finalResponseArrivingAfterDeadlineIsNeverReturnedAsSuccess() throws Exception {
        var release = new CountDownLatch(1);
        var lateResponse = new CountDownLatch(1);
        var approved = publicAddress();
        try (var service = new WebsiteCheckService((uri, ip, timeout, deadline) -> {
            waitIgnoringInterrupts(release, new CountDownLatch(0));
            lateResponse.countDown();
            return OK;
        }, host -> new InetAddress[]{approved}, PHASE_LIMIT, Duration.ofMillis(350), 1)) {
            try {
                assertDeadline(() -> service.check(URL));
            } finally {
                release.countDown();
            }
            assertTrue(lateResponse.await(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void redirectHopReceivesOnlyTheRemainingBudget() throws Exception {
        var first = new AtomicReference<Duration>();
        var second = new AtomicReference<Duration>();
        var release = new CountDownLatch(1);
        var approved = publicAddress();
        try (var service = new WebsiteCheckService((uri, ip, timeout, deadline) -> {
            if (uri.getPath().equals("/")) {
                first.set(timeout);
                try {
                    Thread.sleep(140);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return response(302, Map.of("Location", List.of("/next")));
            }
            second.set(timeout);
            waitIgnoringInterrupts(release, new CountDownLatch(0));
            return OK;
        }, host -> new InetAddress[]{approved}, PHASE_LIMIT, Duration.ofMillis(700), 1)) {
            try {
                long started = System.nanoTime();
                assertDeadline(() -> service.check(URL));
                reportElapsed("Redirect chain", started);
                assertTrue(first.get().minus(second.get()).toMillis() >= 120);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void shutdownCancelsAnActiveCallerEvenWhenDnsIgnoresInterruption() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var worker = new AtomicReference<Thread>();
        var dials = new AtomicInteger();
        try (var service = new WebsiteCheckService((uri, ip, timeout, deadline) -> {
            dials.incrementAndGet();
            return OK;
        }, host -> {
            worker.set(Thread.currentThread());
            entered.countDown();
            waitIgnoringInterrupts(release, interrupted);
            return new InetAddress[]{publicAddress()};
        })) {
            var future = CompletableFuture.supplyAsync(() ->
                    assertThrows(RequestCapacityException.class, () -> service.check(URL)).getMessage());
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                service.close();
                assertEquals("Website check service unavailable", future.get(2, TimeUnit.SECONDS));
                assertTrue(interrupted.await(2, TimeUnit.SECONDS));
                assertEquals("Website check service unavailable",
                        assertThrows(RequestCapacityException.class, () -> service.check(URL)).getMessage());
            } finally {
                release.countDown();
            }
            worker.get().join(2000);
            assertFalse(worker.get().isAlive(), "The shutdown worker must terminate after DNS returns");
            assertEquals(0, dials.get(), "Cancelled DNS results must never open a socket");
        }
    }

    @Test
    void shutdownStaysUnavailableWhenSocketClosureLetsTheWorkerFailFirst() throws Exception {
        var attached = new CountDownLatch(1);
        var socketClosed = new CountDownLatch(1);
        var callerReturned = new CountDownLatch(1);
        var closeCalls = new AtomicInteger();
        Socket socket = new Socket() {
            @Override
            public void close() throws IOException {
                super.close();
                closeCalls.incrementAndGet();
                socketClosed.countDown();
                // Let the worker and caller finish before the shutdown thread reaches future.cancel().
                waitIgnoringInterrupts(callerReturned, new CountDownLatch(0));
            }
        };
        try (var service = new WebsiteCheckService((uri, ip, timeout, deadline) -> {
            deadline.attach(socket);
            attached.countDown();
            waitIgnoringInterrupts(socketClosed, new CountDownLatch(0));
            throw new SocketException("Controlled socket closed");
        }, host -> new InetAddress[]{publicAddress()})) {
            var caller = CompletableFuture.supplyAsync(() -> {
                try {
                    return assertThrows(RuntimeException.class, () -> service.check(URL));
                } finally {
                    callerReturned.countDown();
                }
            });
            try {
                assertTrue(attached.await(2, TimeUnit.SECONDS));
                service.close();
                RuntimeException outcome = caller.get(2, TimeUnit.SECONDS);
                var unavailable = assertInstanceOf(RequestCapacityException.class, outcome, outcome.toString());
                var response = new GlobalExceptionHandler().handleCapacityExceeded(unavailable);
                assertEquals(503, response.getStatusCode().value());
                assertEquals(Map.of("error", "Website check service unavailable"), response.getBody());
                service.close();
                assertEquals(1, closeCalls.get());
                assertThrows(RequestCapacityException.class, () -> service.check(URL));
            } finally {
                callerReturned.countDown();
                if (!socket.isClosed()) socket.close();
            }
        }
    }

    @Test
    void deadlineRecordedFirstStaysA400WhenShutdownAlsoCancelsTheFuture() throws Exception {
        var attached = new CountDownLatch(1);
        var closingSocket = new CountDownLatch(1);
        var finishClose = new CountDownLatch(1);
        var releaseWorker = new CountDownLatch(1);
        var closes = new AtomicInteger();
        Socket socket = gatedSocket(closingSocket, finishClose, closes);
        try (var service = waitingOnSocket(socket, attached, releaseWorker)) {
            var caller = CompletableFuture.supplyAsync(() ->
                    assertThrows(BadRequestException.class, () -> service.check(URL)));
            try {
                assertTrue(attached.await(2, TimeUnit.SECONDS));
                assertTrue(closingSocket.await(2, TimeUnit.SECONDS)); // Deadline has already started aborting.
                service.close();
                finishClose.countDown();
                var response = new GlobalExceptionHandler().handleBadRequest(caller.get(2, TimeUnit.SECONDS));
                assertEquals(400, response.getStatusCode().value());
                assertEquals(Map.of("error", "Request exceeded total deadline"), response.getBody());
                assertEquals(1, closes.get());
            } finally {
                finishClose.countDown();
                releaseWorker.countDown();
                if (!socket.isClosed()) socket.close();
            }
        }
    }

    @Test
    void shutdownRecordedFirstStaysA503WhenTheWaitExpiresDuringSocketClose() throws Exception {
        var attached = new CountDownLatch(1);
        var closingSocket = new CountDownLatch(1);
        var finishClose = new CountDownLatch(1);
        var releaseWorker = new CountDownLatch(1);
        var closes = new AtomicInteger();
        Socket socket = gatedSocket(closingSocket, finishClose, closes);
        try (var service = waitingOnSocket(socket, attached, releaseWorker)) {
            var caller = CompletableFuture.supplyAsync(() ->
                    assertThrows(RequestCapacityException.class, () -> service.check(URL)));
            CompletableFuture<Void> shutdown = null;
            try {
                assertTrue(attached.await(2, TimeUnit.SECONDS));
                shutdown = CompletableFuture.runAsync(service::close);
                assertTrue(closingSocket.await(2, TimeUnit.SECONDS));
                assertEquals("Website check service unavailable",
                        assertThrows(RequestCapacityException.class, () -> service.check(URL)).getMessage());
                // The worker is still blocked and close cannot yet cancel the future. Only the wait can expire.
                var response = new GlobalExceptionHandler().handleCapacityExceeded(caller.get(2, TimeUnit.SECONDS));
                assertEquals(503, response.getStatusCode().value());
                assertEquals(Map.of("error", "Website check service unavailable"), response.getBody());
                assertEquals(1, closes.get());
            } finally {
                finishClose.countDown();
                releaseWorker.countDown();
                if (shutdown != null) shutdown.get(2, TimeUnit.SECONDS);
                if (!socket.isClosed()) socket.close();
            }
        }
    }

    @Test
    void callerInterruptionCancelsWorkAndPreservesInterruptStatus() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var callerError = new AtomicReference<Throwable>();
        var callerInterruptStatus = new AtomicReference<Boolean>();
        try (var service = new WebsiteCheckService((uri, ip, timeout, deadline) -> {
            throw new AssertionError("Cancelled lookup must not connect");
        }, host -> {
            entered.countDown();
            waitIgnoringInterrupts(release, interrupted);
            return new InetAddress[]{publicAddress()};
        })) {
            Thread caller = new Thread(() -> {
                try {
                    service.check(URL);
                } catch (Throwable ex) {
                    callerError.set(ex);
                    callerInterruptStatus.set(Thread.currentThread().isInterrupted());
                }
            });
            caller.setDaemon(true);
            caller.start();
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                caller.interrupt();
                caller.join(2000);
                assertFalse(caller.isAlive());
                assertInstanceOf(BadRequestException.class, callerError.get());
                assertEquals("Request failed", callerError.get().getMessage());
                assertEquals(Boolean.TRUE, callerInterruptStatus.get());
                assertTrue(interrupted.await(2, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
    }

    private static Socket gatedSocket(CountDownLatch closing, CountDownLatch finish, AtomicInteger closes) {
        return new Socket() {
            @Override
            public void close() throws IOException {
                super.close();
                closes.incrementAndGet();
                closing.countDown();
                waitIgnoringInterrupts(finish, new CountDownLatch(0));
            }
        };
    }

    private static WebsiteCheckService waitingOnSocket(Socket socket, CountDownLatch attached,
                                                       CountDownLatch release) throws Exception {
        var address = publicAddress();
        return new WebsiteCheckService((uri, ip, timeout, deadline) -> {
            deadline.attach(socket);
            attached.countDown();
            waitIgnoringInterrupts(release, new CountDownLatch(0));
            return OK;
        }, host -> new InetAddress[]{address}, PHASE_LIMIT, Duration.ofMillis(700), 1);
    }

    private static void awaitRecovery(WebsiteCheckService service) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (true) {
            try {
                assertEquals(200, service.check("https://recovery.invalid/next").getHttpStatusCode());
                return;
            } catch (RequestCapacityException ex) {
                if (System.nanoTime() >= until) throw ex;
                Thread.sleep(10);
            }
        }
    }

    private static void waitIgnoringInterrupts(CountDownLatch release, CountDownLatch interrupted) {
        long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (true) {
            try {
                if (release.await(until - System.nanoTime(), TimeUnit.NANOSECONDS)) return;
                throw new AssertionError("Test did not release blocked worker");
            } catch (InterruptedException ex) {
                interrupted.countDown();
            }
        }
    }

    private static void assertDeadline(Runnable call) {
        assertEquals("Request exceeded total deadline", assertThrows(BadRequestException.class, call::run).getMessage());
    }

    private static void reportElapsed(String scenario, long started) {
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertTrue(millis < 2000, "Expected bounded caller wait: " + millis + " ms");
        System.out.println(scenario + " returned after " + millis + " ms");
    }

    static InetAddress publicAddress() throws java.net.UnknownHostException {
        return InetAddress.getByAddress(new byte[]{93, (byte) 184, (byte) 215, 14});
    }

    private static WebsiteHttpTransport.Response response(int status, Map<String, List<String>> headers) {
        return new WebsiteHttpTransport.Response(status, HttpHeaders.of(headers, (name, value) -> true));
    }
}
