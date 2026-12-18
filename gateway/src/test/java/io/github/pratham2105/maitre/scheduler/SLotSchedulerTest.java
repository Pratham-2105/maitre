package io.github.pratham2105.maitre.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SlotSchedulerTest {

    private static final SchedulingPolicy FIFO = new FifoPolicy();

    @Test
    void neverMoreThanSlotsInFlight() throws Exception {
        SlotScheduler scheduler = new SlotScheduler(4, 64, Duration.ofSeconds(10), FIFO);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            threads.add(Thread.ofVirtual().start(() -> {
                try (SlotScheduler.Permit permit = scheduler.acquire()) {
                    maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
                    sleep(50);
                    running.decrementAndGet();
                }
            }));
        }
        for (Thread t : threads) {
            t.join();
        }

        assertThat(maxRunning.get()).isEqualTo(4);
        assertThat(scheduler.inFlight()).isZero();
    }

    @Test
    void waitersAreAdmittedInArrivalOrder() throws Exception {
        SlotScheduler scheduler = new SlotScheduler(1, 64, Duration.ofSeconds(10), FIFO);
        SlotScheduler.Permit holder = scheduler.acquire();
        List<Integer> admitted = Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            int id = i;
            threads.add(Thread.ofVirtual().start(() -> {
                try (SlotScheduler.Permit permit = scheduler.acquire()) {
                    admitted.add(id);
                }
            }));
            awaitQueued(scheduler, i); // thread i is queued before thread i+1 starts
        }

        holder.close();
        for (Thread t : threads) {
            t.join();
        }

        assertThat(admitted).containsExactly(1, 2, 3);
    }

    @Test
    void closingAPermitTwiceFreesOnlyOneSlot() {
        SlotScheduler scheduler = new SlotScheduler(2, 64, Duration.ofSeconds(10), FIFO);
        SlotScheduler.Permit first = scheduler.acquire();
        scheduler.acquire(); // the second slot stays taken

        first.close();
        first.close();

        assertThat(scheduler.inFlight()).isEqualTo(1);
    }

    @Test
    void fullQueueIsRejectedImmediately() throws Exception {
        SlotScheduler scheduler = new SlotScheduler(1, 1, Duration.ofSeconds(10), FIFO);
        SlotScheduler.Permit holder = scheduler.acquire();
        Thread waiter = Thread.ofVirtual().start(() -> scheduler.acquire().close());
        awaitQueued(scheduler, 1);

        assertThatThrownBy(scheduler::acquire)
                .isInstanceOf(SchedulerRejectedException.class)
                .hasMessageContaining("Queue full");

        holder.close();
        waiter.join();
        assertThat(scheduler.inFlight()).isZero();
    }

    @Test
    void waiterThatTimesOutLeavesTheQueue() {
        SlotScheduler scheduler = new SlotScheduler(1, 64, Duration.ofMillis(100), FIFO);
        SlotScheduler.Permit holder = scheduler.acquire();

        assertThatThrownBy(scheduler::acquire)
                .isInstanceOf(SchedulerRejectedException.class)
                .hasMessageContaining("No free slot");
        assertThat(scheduler.queued()).isZero();

        holder.close();
        assertThat(scheduler.inFlight()).isZero();
    }

    private static void awaitQueued(SlotScheduler scheduler, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (scheduler.queued() < expected) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("expected " + expected + " queued, got " + scheduler.queued());
            }
            Thread.sleep(5);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}