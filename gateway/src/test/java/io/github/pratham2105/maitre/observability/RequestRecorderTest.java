package io.github.pratham2105.maitre.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import io.github.pratham2105.maitre.observability.RequestTrace.Outcome;
import io.github.pratham2105.maitre.scheduler.SlotScheduler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RequestRecorderTest {

    private final RequestLogRepository repository = mock(RequestLogRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final RequestRecorder recorder =
            new RequestRecorder(repository, registry, JsonMapper.builder().build(), mock(SlotScheduler.class));

    @Test
    void streamLinesGiveTokenTimingsAndExactUsage() throws Exception {
        RequestTrace trace = new RequestTrace(7L, true, 100);
        trace.admitted();

        recorder.onStreamData(trace, "{\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":null}}]}");
        recorder.onStreamData(trace, "{\"choices\":[{\"delta\":{\"content\":\"1\"}}]}");
        Thread.sleep(5);
        recorder.onStreamData(trace, "{\"choices\":[{\"delta\":{\"content\":\",\"}}]}");
        Thread.sleep(5);
        recorder.onStreamData(trace, "{\"choices\":[{\"delta\":{\"content\":\" 2\"}}]}");
        recorder.onStreamData(trace, "{\"choices\":[{\"finish_reason\":\"stop\",\"delta\":{}}],"
                + "\"timings\":{\"cache_n\":4,\"prompt_n\":12,\"predicted_n\":3}}");
        trace.finish(Outcome.OK, 200);

        assertThat(trace.tokenEvents()).isEqualTo(3);   // the role-only chunk is not a token
        assertThat(trace.outputTokens()).isEqualTo(3);
        assertThat(trace.promptTokens()).isEqualTo(16); // cached + newly processed
        assertThat(trace.ttftMs()).isNotNull();
        assertThat(trace.itlMs()).isGreaterThanOrEqualTo(4.0);
    }

    @Test
    void recordCountsByOutcomeAndSavesOneRowOffThread() {
        RequestTrace trace = new RequestTrace(7L, false, 50);
        trace.admitted();
        trace.usage(10, 20);
        trace.finish(Outcome.OK, 200);

        recorder.record(trace);

        assertThat(registry.counter("maitre.requests", "stream", "false", "outcome", "ok").count()).isEqualTo(1.0);
        assertThat(registry.find("maitre.e2e").timer().count()).isEqualTo(1);
        verify(repository, timeout(1000)).save(any(RequestLog.class));
    }

    @Test
    void unclassifiedExitIsRecordedAsErrorWithoutPollutingLatencies() {
        RequestTrace trace = new RequestTrace(7L, true, null);

        recorder.record(trace);

        assertThat(trace.outcome()).isEqualTo(Outcome.UPSTREAM_ERROR);
        assertThat(trace.status()).isEqualTo(500);
        assertThat(registry.find("maitre.e2e").timer()).isNull();
    }
}