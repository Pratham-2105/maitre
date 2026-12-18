package io.github.pratham2105.maitre.scheduler;

/** No slot for this request: the queue is full, or it waited longer than max-wait. Becomes a 503. */
public class SchedulerRejectedException extends RuntimeException {

    /** A rough hint: at ~30 tok/s per slot, a typical answer frees a slot within a few seconds. */
    public static final int RETRY_AFTER_SECONDS = 5;

    public SchedulerRejectedException(String message) {
        super(message);
    }
}