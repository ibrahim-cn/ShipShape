package com.shipshape.backend.service;

import java.util.concurrent.atomic.AtomicBoolean;

/** Keeps the upload permit until MVC and every accepted worker have actually finished. */
public final class ProjectUploadLease implements AutoCloseable {
    public static final String ATTRIBUTE = "shipshape.projectUploadLease";

    private final Runnable release;
    private int references = 1;
    private boolean requestClosed;

    public ProjectUploadLease(Runnable release) {
        this.release = release;
    }

    synchronized Hold retain() {
        if (requestClosed) {
            throw new IllegalStateException("Project upload is already closed");
        }
        references++;
        return new Hold(this);
    }

    @Override
    public synchronized void close() {
        if (!requestClosed) {
            requestClosed = true;
            releaseReference();
        }
    }

    private synchronized void releaseReference() {
        if (--references == 0) release.run();
    }

    static final class Hold implements AutoCloseable {
        private final ProjectUploadLease lease;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Hold(ProjectUploadLease lease) {
            this.lease = lease;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) lease.releaseReference();
        }
    }
}
