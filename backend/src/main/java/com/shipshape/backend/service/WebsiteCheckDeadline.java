package com.shipshape.backend.service;

import com.shipshape.backend.exception.BadRequestException;
import com.shipshape.backend.exception.RequestCapacityException;

import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

final class WebsiteCheckDeadline {
    enum Cancellation {
        DEADLINE, SHUTDOWN, INTERRUPTED;

        RuntimeException failure() {
            return switch (this) {
                case DEADLINE -> new BadRequestException("Request exceeded total deadline");
                case SHUTDOWN -> new RequestCapacityException("Website check service unavailable");
                case INTERRUPTED -> new BadRequestException("Request failed");
            };
        }
    }

    private final long started = System.nanoTime();
    private final long budgetNanos;
    private final AtomicReference<Socket> activeSocket = new AtomicReference<>();
    private final AtomicReference<Cancellation> cancellation = new AtomicReference<>();

    WebsiteCheckDeadline(Duration budget) {
        budgetNanos = budget.toNanos();
    }

    long elapsedNanos() {
        return System.nanoTime() - started;
    }

    long remainingNanos() {
        long remaining = budgetNanos - elapsedNanos();
        if (remaining <= 0) {
            cancellation.compareAndSet(null, Cancellation.DEADLINE);
        }
        Cancellation reason = cancellation();
        if (reason != null) {
            throw reason.failure();
        }
        return remaining;
    }

    Duration cappedBy(Duration phaseLimit) {
        return Duration.ofNanos(Math.min(phaseLimit.toNanos(), remainingNanos()));
    }

    Socket attach(Socket socket) throws IOException {
        if (!activeSocket.compareAndSet(null, socket)) {
            socket.close();
            throw new IOException("Website connection already active");
        }
        try {
            // A cancellation racing socket creation must close the new socket before it can dial.
            remainingNanos();
            return socket;
        } catch (BadRequestException | RequestCapacityException ex) {
            closeSocket();
            throw ex;
        }
    }

    Cancellation recordCancellation(Cancellation requested) {
        // First recorded reason wins. An already elapsed budget counts as expiry on first cancellation.
        Cancellation reason = elapsedNanos() >= budgetNanos ? Cancellation.DEADLINE : requested;
        cancellation.compareAndSet(null, reason);
        return cancellation();
    }

    Cancellation cancellation() {
        return cancellation.get();
    }

    void closeSocket() {
        Socket socket = activeSocket.getAndSet(null);
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Cleanup must not replace the response or the original error.
            }
        }
    }
}
