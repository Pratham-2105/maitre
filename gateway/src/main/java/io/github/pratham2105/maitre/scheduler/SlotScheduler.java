package io.github.pratham2105.maitre.scheduler;

import io.github.pratham2105.maitre.config.MaitreProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Admission control: at most `slots` requests reach llama.cpp at once; the rest wait here,
 * ordered by the SchedulingPolicy. In-memory on purpose: a waiting request is an open HTTP
 * connection held by this process, so the queue cannot usefully outlive it.
 */
@Component
public class SlotScheduler {

    /** What a policy may look at when ordering waiting requests. */
    public record Ticket(long seq, Instant arrivedAt) {
    }

    private static final class Waiter {
        final Ticket ticket;
        final Condition wakeUp;
        boolean admitted; // guarded by lock

        Waiter(Ticket ticket, Condition wakeUp) {
            this.ticket = ticket;
            this.wakeUp = wakeUp;
        }
    }

    private final int slots;
    private final int maxQueue;
    private final Duration maxWait;
    private final ReentrantLock lock = new ReentrantLock();
    private final PriorityQueue<Waiter> waiting;
    private final AtomicLong arrivals = new AtomicLong();
    private int inFlight; // guarded by lock

    @Autowired
    public SlotScheduler(MaitreProperties maitre, SchedulerProperties properties, SchedulingPolicy policy) {
        this(maitre.llamaCpp().slots(), properties.maxQueue(), properties.maxWait(), policy);
    }

    SlotScheduler(int slots, int maxQueue, Duration maxWait, SchedulingPolicy policy) {
        this.slots = slots;
        this.maxQueue = maxQueue;
        this.maxWait = maxWait;
        this.waiting = new PriorityQueue<>(Comparator
                .comparingLong((Waiter w) -> policy.rank(w.ticket))
                .thenComparingLong(w -> w.ticket.seq()));
    }

    /** Blocks until a slot is free. Close the returned Permit to free the slot. */
    public Permit acquire() {
        lock.lock();
        try {
            // Only take a slot directly if nobody is waiting; otherwise a newcomer would jump the queue.
            if (inFlight < slots && waiting.isEmpty()) {
                inFlight++;
                return new Permit();
            }
            if (waiting.size() >= maxQueue) {
                throw new SchedulerRejectedException("Queue full (" + maxQueue + " waiting); try again shortly");
            }
            Waiter me = new Waiter(new Ticket(arrivals.incrementAndGet(), Instant.now()), lock.newCondition());
            waiting.add(me);
            return awaitTurn(me);
        } finally {
            lock.unlock();
        }
    }

    // Runs with the lock held; awaitNanos releases it while this thread sleeps.
    private Permit awaitTurn(Waiter me) {
        long remaining = maxWait.toNanos();
        try {
            while (!me.admitted) {
                if (remaining <= 0) {
                    waiting.remove(me);
                    throw new SchedulerRejectedException("No free slot within " + maxWait + "; try again shortly");
                }
                remaining = me.wakeUp.awaitNanos(remaining);
            }
            return new Permit();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (me.admitted) {
                releaseSlot(); // a slot was handed to us just as we were interrupted: pass it on
            } else {
                waiting.remove(me);
            }
            throw new SchedulerRejectedException("Interrupted while waiting for a slot");
        }
    }

    private void releaseSlot() {
        lock.lock();
        try {
            Waiter next = waiting.poll();
            if (next != null) {
                next.admitted = true; // hand the slot straight over, so inFlight stays the same
                next.wakeUp.signal();
            } else {
                inFlight--;
            }
        } finally {
            lock.unlock();
        }
    }

    public int inFlight() {
        lock.lock();
        try {
            return inFlight;
        } finally {
            lock.unlock();
        }
    }

    public int queued() {
        lock.lock();
        try {
            return waiting.size();
        } finally {
            lock.unlock();
        }
    }

    /** One slot. Closing twice is safe, so every exit path can simply close it. */
    public final class Permit implements AutoCloseable {
        private final AtomicBoolean released = new AtomicBoolean(false);

        private Permit() {
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                releaseSlot();
            }
        }
    }
}