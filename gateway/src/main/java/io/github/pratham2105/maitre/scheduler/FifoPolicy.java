package io.github.pratham2105.maitre.scheduler;

import org.springframework.stereotype.Component;

@Component
public class FifoPolicy implements SchedulingPolicy {

    @Override
    public long rank(SlotScheduler.Ticket ticket) {
        return ticket.seq();
    }
}