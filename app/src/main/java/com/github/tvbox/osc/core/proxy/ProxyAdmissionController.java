package com.github.tvbox.osc.core.proxy;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** Two-level bounded admission for synchronous upstream exchanges. */
public final class ProxyAdmissionController implements AutoCloseable {
    public enum Status { ACQUIRED, OVERLOADED, QUEUE_TIMEOUT, STOPPED, CANCELLED }

    public static final class Admission {
        private final Status status;
        private final PermitLease lease;
        private Admission(Status status, PermitLease lease) {
            this.status = status;
            this.lease = lease;
        }
        public Status status() { return status; }
        public PermitLease lease() { return lease; }
        public boolean acquired() { return status == Status.ACQUIRED; }
    }

    public final class PermitLease implements AutoCloseable {
        private final AtomicBoolean closed = new AtomicBoolean();
        private PermitLease() { }
        public boolean closed() { return closed.get(); }
        @Override public void close() {
            if (!closed.compareAndSet(false, true)) return;
            lock.lock();
            try {
                running.decrementAndGet();
                releases.incrementAndGet();
                if (queued.get() > 0) available.signal();
            } finally {
                lock.unlock();
            }
        }
    }

    private final ReentrantLock lock = new ReentrantLock(true);
    private final Condition available = lock.newCondition();
    private final int maxInFlight;
    private final int maxQueued;
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicLong releases = new AtomicLong();
    private final AtomicBoolean accepting = new AtomicBoolean(true);

    public ProxyAdmissionController(int maxInFlight, int maxQueued) {
        if (maxInFlight <= 0 || maxQueued < 0) throw new IllegalArgumentException("invalid proxy limits");
        this.maxInFlight = maxInFlight;
        this.maxQueued = maxQueued;
    }

    public Admission acquire(long queueWaitMs) {
        if (queueWaitMs < 0) throw new IllegalArgumentException("queueWaitMs < 0");
        long remainingNanos = TimeUnit.MILLISECONDS.toNanos(queueWaitMs);
        lock.lock();
        try {
            if (!accepting.get()) return new Admission(Status.STOPPED, null);
            // A new arrival cannot bypass owners that were already queued.
            if (running.get() < maxInFlight && queued.get() == 0) {
                running.incrementAndGet();
                return new Admission(Status.ACQUIRED, new PermitLease());
            }
            if (queued.get() >= maxQueued) return new Admission(Status.OVERLOADED, null);
            queued.incrementAndGet();
            try {
                while (accepting.get()) {
                    if (running.get() < maxInFlight) {
                        running.incrementAndGet();
                        return new Admission(Status.ACQUIRED, new PermitLease());
                    }
                    if (remainingNanos <= 0L) return new Admission(Status.QUEUE_TIMEOUT, null);
                    try {
                        remainingNanos = available.awaitNanos(remainingNanos);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return new Admission(Status.CANCELLED, null);
                    }
                }
                // close() signals every queued owner; none sleeps until its original deadline.
                return new Admission(Status.STOPPED, null);
            } finally {
                queued.decrementAndGet();
            }
        } finally {
            lock.unlock();
        }
    }

    public int running() { return running.get(); }
    public int queued() { return queued.get(); }
    public int maxQueued() { return maxQueued; }
    public long releaseCount() { return releases.get(); }
    public boolean accepting() { return accepting.get(); }

    /** Stops admissions and wakes all queued owners. Active exchanges still own their leases. */
    @Override public void close() {
        lock.lock();
        try {
            accepting.set(false);
            available.signalAll();
        } finally {
            lock.unlock();
        }
    }
}
