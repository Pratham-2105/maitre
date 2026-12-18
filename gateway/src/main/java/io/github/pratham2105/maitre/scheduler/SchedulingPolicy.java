package io.github.pratham2105.maitre.scheduler;

public interface SchedulingPolicy {

    /** Lower rank is admitted first; equal ranks go to the earlier arrival. */
    long rank(SlotScheduler.Ticket ticket);
}