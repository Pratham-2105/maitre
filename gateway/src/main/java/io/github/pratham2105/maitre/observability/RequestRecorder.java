package io.github.pratham2105.maitre.observability;

import io.github.pratham2105.maitre.scheduler.SlotScheduler;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns a finished RequestTrace into Prometheus metrics and one request_log row.
 * Labels are only `stream` and `outcome`: never key ids or request ids (unbounded cardinality).
 */
@Component
public class RequestRecorder {

    private static final Logger log = LoggerFactory.getLogger(RequestRecorder.class);

    private final RequestLogRepository repository;
    private final MeterRegistry registry;
    private final JsonMapper json;

    public RequestRecorder(RequestLogRepository repository, MeterRegistry registry, JsonMapper json,
                           SlotScheduler scheduler) {
        this.repository = repository;
        this.registry = registry;
        this.json = json;
        Gauge.builder("maitre.scheduler.in.flight", scheduler, SlotScheduler::inFlight)
                .description("Requests currently at llama.cpp").register(registry);
        Gauge.builder("maitre.scheduler.queued", scheduler, SlotScheduler::queued)
                .description("Requests waiting for a slot").register(registry);
    }

    /** Called with each SSE payload (the JSON after "data:") before it is sent to the client. */
    public void onStreamData(RequestTrace trace, String data) {
        if (data.contains("\"content\":\"")) { // a real token; the role-only first chunk has content null
            trace.tokenArrived();
        }
        if (data.contains("\"timings\"")) { // only llama.cpp's final chunk carries exact counts
            readTimings(trace, data);
        }
    }

    private void readTimings(RequestTrace trace, String data) {
        try {
            JsonNode timings = json.readTree(data).path("timings");
            JsonNode predicted = timings.path("predicted_n");
            JsonNode prompt = timings.path("prompt_n");
            JsonNode cached = timings.path("cache_n"); // prompt tokens reused from the KV cache
            if (predicted.isNumber() && prompt.isNumber()) {
                int promptTotal = prompt.intValue() + (cached.isNumber() ? cached.intValue() : 0);
                trace.usage(promptTotal, predicted.intValue());
            }
        } catch (RuntimeException e) {
            // Metrics must never break a stream; fall back to counted tokens.
            log.debug("Could not read llama.cpp timings: {}", e.getMessage());
        }
    }

    public void record(RequestTrace trace) {
        if (!trace.isFinished()) {
            trace.finish(RequestTrace.Outcome.UPSTREAM_ERROR, 500); // an exit path nobody classified
        }
        String stream = String.valueOf(trace.streaming());
        String outcome = trace.outcome().name().toLowerCase();

        registry.counter("maitre.requests", "stream", stream, "outcome", outcome).increment();
        timer("maitre.queue.wait", stream).record(Duration.ofMillis(trace.queueWaitMs()));

        // Latency percentiles only for successful requests; failures are counted above, not mixed in.
        if (trace.outcome() == RequestTrace.Outcome.OK) {
            timer("maitre.e2e", stream).record(Duration.ofMillis(trace.e2eMs()));
            if (trace.ttftMs() != null) {
                timer("maitre.ttft", stream).record(Duration.ofMillis(trace.ttftMs()));
            }
            if (trace.itlMs() != null) {
                timer("maitre.itl", stream).record(Duration.ofNanos(Math.round(trace.itlMs() * 1_000_000)));
            }
            if (trace.outputTokens() != null) {
                DistributionSummary.builder("maitre.output.tokens").tag("stream", stream)
                        .publishPercentileHistogram().register(registry).record(trace.outputTokens());
            }
        }

        // Off the request path: a slow or down database must never delay or fail a response.
        Thread.startVirtualThread(() -> save(trace));
    }

    private Timer timer(String name, String stream) {
        return Timer.builder(name).tag("stream", stream).publishPercentileHistogram().register(registry);
    }

    private void save(RequestTrace trace) {
        try {
            repository.save(RequestLog.from(trace));
        } catch (RuntimeException e) {
            log.warn("Could not write request_log row: {}", e.getMessage());
        }
    }
}