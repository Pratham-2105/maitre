package io.github.pratham2105.maitre.proxy;

import io.github.pratham2105.maitre.auth.ApiKeyPrincipal;
import io.github.pratham2105.maitre.observability.RequestRecorder;
import io.github.pratham2105.maitre.observability.RequestTrace;
import io.github.pratham2105.maitre.observability.RequestTrace.Outcome;
import io.github.pratham2105.maitre.proxy.LlamaCppClient.StreamCancellationToken;
import io.github.pratham2105.maitre.proxy.LlamaCppClient.UpstreamStream;
import io.github.pratham2105.maitre.scheduler.SchedulerRejectedException;
import io.github.pratham2105.maitre.scheduler.SlotScheduler;
import io.github.pratham2105.maitre.scheduler.SlotScheduler.Permit;
import jakarta.validation.Valid;
import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.ThreadFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/v1/chat/completions")
public class ChatCompletionController {

    // 0 = no servlet async timeout; LlamaCppClient's timeouts decide when a stuck stream dies.
    private static final long NO_EMITTER_TIMEOUT = 0L;
    private static final ThreadFactory STREAM_THREADS = Thread.ofVirtual().name("maitre-stream-", 0).factory();
    private static final int CLIENT_CLOSED = 499; // nginx's convention for "client went away"

    private final LlamaCppClient llamaCppClient;
    private final SlotScheduler scheduler;
    private final RequestRecorder recorder;

    public ChatCompletionController(LlamaCppClient llamaCppClient, SlotScheduler scheduler, RequestRecorder recorder) {
        this.llamaCppClient = llamaCppClient;
        this.scheduler = scheduler;
        this.recorder = recorder;
    }

    // One endpoint, two response shapes. Spring picks the response writer from the DECLARED
    // return type, and both a single JSON body and an SSE stream fit ResponseBodyEmitter.
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ResponseBodyEmitter> chatCompletions(
            @AuthenticationPrincipal ApiKeyPrincipal principal,
            @Valid @RequestBody ChatCompletionRequest request) throws IOException {
        RequestTrace trace = new RequestTrace(principal.id(), request.isStreaming(), request.maxTokens());
        return request.isStreaming() ? stream(request, trace) : completeOnce(request, trace);
    }

    private Permit admit(RequestTrace trace) {
        try {
            Permit permit = scheduler.acquire();
            trace.admitted();
            return permit;
        } catch (SchedulerRejectedException ex) {
            trace.finish(Outcome.REJECTED, 503);
            recorder.record(trace);
            throw ex;
        }
    }

    private ResponseEntity<ResponseBodyEmitter> completeOnce(ChatCompletionRequest request, RequestTrace trace)
            throws IOException {
        ChatCompletionResponse response;
        try (Permit permit = admit(trace)) {
            response = llamaCppClient.complete(request);
        } catch (LlamaCppException ex) {
            trace.finish(Outcome.UPSTREAM_ERROR, ex.getStatus().value());
            recorder.record(trace);
            throw ex;
        }
        if (response.usage() != null) {
            trace.usage(response.usage().promptTokens(), response.usage().completionTokens());
        }
        trace.finish(Outcome.OK, 200);
        recorder.record(trace);

        ResponseBodyEmitter emitter = new ResponseBodyEmitter();
        emitter.send(response, MediaType.APPLICATION_JSON);
        emitter.complete();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(emitter);
    }

    private ResponseEntity<ResponseBodyEmitter> stream(ChatCompletionRequest request, RequestTrace trace) {
        Permit permit = admit(trace);
        try {
            // Opened before the response starts, so "llama.cpp is down" is still a normal 502.
            UpstreamStream upstream = llamaCppClient.openStream(request);

            SseEmitter emitter = new SseEmitter(NO_EMITTER_TIMEOUT);
            StreamCancellationToken token = new StreamCancellationToken();
            emitter.onCompletion(token::cancel);
            emitter.onTimeout(token::cancel);
            emitter.onError(ex -> token.cancel());

            STREAM_THREADS.newThread(() -> relay(upstream, emitter, token, permit, trace)).start();
            return ResponseEntity.ok().body(emitter);
        } catch (RuntimeException ex) {
            permit.close(); // the relay thread never started, so nothing else would free the slot
            int status = ex instanceof LlamaCppException upstreamError ? upstreamError.getStatus().value() : 500;
            trace.finish(Outcome.UPSTREAM_ERROR, status);
            recorder.record(trace);
            throw ex;
        }
    }

    private void relay(UpstreamStream upstream, SseEmitter emitter, StreamCancellationToken token,
                       Permit permit, RequestTrace trace) {
        // Frees the slot on every exit (done, client gone, idle timeout, upstream error),
        // and only after relayLines has closed the llama.cpp connection.
        try (permit) {
            llamaCppClient.relayLines(upstream, token, line -> forward(line, emitter, token, trace));
            if (token.isCancelled()) {
                trace.finish(Outcome.CANCELLED, CLIENT_CLOSED);
            } else {
                trace.finish(Outcome.OK, 200);
                emitter.complete();
            }
        } catch (LlamaCppException ex) {
            // The 200 status is already sent, so the error can only travel inside the stream.
            trace.finish(Outcome.UPSTREAM_ERROR, ex.getStatus().value());
            sendErrorEvent(emitter, ex);
        } finally {
            recorder.record(trace);
        }
    }

    private void forward(String line, SseEmitter emitter, StreamCancellationToken token, RequestTrace trace)
            throws IOException {
        if (!line.startsWith("data:")) {
            return; // SseEmitter writes its own blank-line separators
        }
        String data = line.substring("data:".length()).trim();
        recorder.onStreamData(trace, data);
        try {
            emitter.send(SseEmitter.event().data(data));
        } catch (IOException | IllegalStateException ex) {
            token.cancel();
            throw new IOException("Client disconnected", ex);
        }
    }

    private static void sendErrorEvent(SseEmitter emitter, LlamaCppException ex) {
        GatewayErrorHandler.ErrorResponse body = new GatewayErrorHandler.ErrorResponse(
                Instant.now(), ex.getStatus().value(), ex.getStatus().getReasonPhrase(), ex.getMessage());
        try {
            emitter.send(SseEmitter.event().name("error").data(body, MediaType.APPLICATION_JSON));
            emitter.complete();
        } catch (IOException | IllegalStateException clientGone) {
            emitter.completeWithError(ex);
        }
    }
}