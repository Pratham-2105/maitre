package io.github.pratham2105.maitre.observability;

import java.time.Instant;

/**
 * Timings and counts for one chat request, filled in as it moves through the gateway.
 * Each phase has one writer thread; starting the relay thread makes earlier writes visible to it.
 */
public final class RequestTrace {

    public enum Outcome { OK, CANCELLED, UPSTREAM_ERROR, REJECTED }

    private final long apiKeyId;
    private final boolean streaming;
    private final Integer maxTokens;
    private final Instant arrivedAt = Instant.now();
    private final long arrivedNanos = System.nanoTime();

    private long admittedNanos = -1;
    private long firstTokenNanos = -1;
    private long lastTokenNanos = -1;
    private long finishedNanos = -1;
    private int tokenEvents;
    private Integer promptTokens;
    private Integer outputTokens;
    private Outcome outcome;
    private int status;

    public RequestTrace(long apiKeyId, boolean streaming, Integer maxTokens) {
        this.apiKeyId = apiKeyId;
        this.streaming = streaming;
        this.maxTokens = maxTokens;
    }

    public void admitted() {
        admittedNanos = System.nanoTime();
    }

    public void tokenArrived() {
        long now = System.nanoTime();
        if (firstTokenNanos < 0) {
            firstTokenNanos = now;
        }
        lastTokenNanos = now;
        tokenEvents++;
    }

    public void usage(int promptTokens, int outputTokens) {
        this.promptTokens = promptTokens;
        this.outputTokens = outputTokens;
    }

    /** The first outcome wins, so a later cleanup path cannot overwrite the real one. */
    public void finish(Outcome outcome, int status) {
        if (this.outcome != null) {
            return;
        }
        this.outcome = outcome;
        this.status = status;
        this.finishedNanos = System.nanoTime();
    }

    public boolean isFinished() {
        return outcome != null;
    }

    /** Time spent waiting for a slot; for a rejected request, until it was rejected. */
    public int queueWaitMs() {
        long end = admittedNanos >= 0 ? admittedNanos : finishedNanos;
        return toMs(end - arrivedNanos);
    }

    public Integer ttftMs() {
        return firstTokenNanos < 0 ? null : toMs(firstTokenNanos - arrivedNanos);
    }

    public Double itlMs() {
        if (tokenEvents < 2) {
            return null;
        }
        return (lastTokenNanos - firstTokenNanos) / 1_000_000.0 / (tokenEvents - 1);
    }

    public int e2eMs() {
        return toMs(finishedNanos - arrivedNanos);
    }

    /** Exact count from llama.cpp when known; for a cancelled stream, the tokens seen so far. */
    public Integer outputTokens() {
        if (outputTokens != null) {
            return outputTokens;
        }
        return tokenEvents > 0 ? tokenEvents : null;
    }

    public long apiKeyId() { return apiKeyId; }
    public boolean streaming() { return streaming; }
    public Integer maxTokens() { return maxTokens; }
    public Instant arrivedAt() { return arrivedAt; }
    public int tokenEvents() { return tokenEvents; }
    public Integer promptTokens() { return promptTokens; }
    public Outcome outcome() { return outcome; }
    public int status() { return status; }

    private static int toMs(long nanos) {
        return (int) (nanos / 1_000_000);
    }
}