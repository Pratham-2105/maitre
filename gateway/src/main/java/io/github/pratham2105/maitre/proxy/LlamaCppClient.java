package io.github.pratham2105.maitre.proxy;

import io.github.pratham2105.maitre.config.MaitreProperties;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * The only class that talks to llama-server. Every upstream failure becomes a
 * LlamaCppException carrying the status the client should see:
 *   400 = llama.cpp rejected the request itself (e.g. prompt too long for a slot)
 *   502 = we could not reach llama.cpp, or the connection broke
 *   504 = llama.cpp was reachable but too slow
 */
@Component
public class LlamaCppClient {

    private static final String CHAT_PATH = "/v1/chat/completions";
    private static final Duration WATCHDOG_TICK = Duration.ofMillis(500);
    private static final int MAX_ERROR_DETAIL_CHARS = 300;

    /** Receives one raw SSE line at a time, e.g. "data: {...}" or "" between events. */
    @FunctionalInterface
    public interface SseLineConsumer {
        void onLine(String line) throws IOException;
    }

    private final RestClient completionClient;
    private final RestClient streamingClient;
    private final Duration streamIdleTimeout;

    public LlamaCppClient(RestClient.Builder builder, MaitreProperties properties) {
        MaitreProperties.LlamaCppProperties cfg = properties.llamaCpp();

        // One JDK HttpClient = one connection pool, shared by both clients below.
        // HTTP/1.1 explicitly: llama-server doesn't speak HTTP/2, so skip the upgrade attempt.
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(cfg.connectTimeout())
                .build();

        // Same pool, different patience: a whole non-streamed answer can take minutes,
        // but a stream should START answering within seconds.
        this.completionClient = buildClient(builder, httpClient, cfg.baseUrl(), cfg.completionTimeout());
        this.streamingClient = buildClient(builder, httpClient, cfg.baseUrl(), cfg.firstTokenTimeout());
        this.streamIdleTimeout = cfg.streamIdleTimeout();
    }

    private static RestClient buildClient(RestClient.Builder builder, HttpClient httpClient,
                                          String baseUrl, Duration readTimeout) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout); // time allowed until llama-server's response starts
        // clone(): the injected builder is stateful; configuring it twice would let the
        // second client overwrite the first one's settings.
        return builder.clone().baseUrl(baseUrl).requestFactory(factory).build();
    }

    // ---------------- non-streaming ----------------

    public ChatCompletionResponse complete(ChatCompletionRequest request) {
        try {
            return completionClient.post()
                    .uri(CHAT_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(ChatCompletionResponse.class);
        } catch (RestClientResponseException ex) {
            // llama-server answered, but with an error status
            throw upstreamError(ex.getStatusCode().value(), ex.getResponseBodyAsString());
        } catch (Exception ex) {
            throw transportError(ex);
        }
    }

    // ---------------- streaming, step 1: open ----------------

    /**
     * Sends a streaming request and returns as soon as llama-server starts answering.
     * Runs BEFORE any byte goes to our client, so a failure here can still become
     * a normal 502/504 JSON response.
     */
    public UpstreamStream openStream(ChatCompletionRequest request) {
        try {
            return streamingClient.post()
                    .uri(CHAT_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .body(request)
                    .exchange((httpRequest, response) -> {
                        int status = response.getStatusCode().value();
                        if (status >= 400) {
                            try (response) { // error path: we own the response, so close it here
                                String body = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                                throw upstreamError(status, body);
                            }
                        }
                        return new UpstreamStream(response);
                    }, false); // false = keep the response open after this lambda; UpstreamStream closes it
        } catch (LlamaCppException ex) {
            throw ex;
        } catch (Exception ex) {
            throw transportError(ex);
        }
    }

    // ---------------- streaming, step 2: relay ----------------

    /**
     * Hands every SSE line from llama-server to the consumer until the stream ends.
     * Returns quietly if the client left (token cancelled). Throws 504 if llama-server
     * goes silent for longer than stream-idle-timeout, 502 if the connection breaks.
     */
    public void relayLines(UpstreamStream upstream, StreamCancellationToken token, SseLineConsumer consumer) {
        token.attach(upstream); // from now on cancel() closes the connection, freeing the llama.cpp slot
        IdleWatchdog watchdog = new IdleWatchdog(streamIdleTimeout, token);
        try (upstream;
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(upstream.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                watchdog.lineArrived();
                consumer.onLine(line);
            }
        } catch (IOException ex) {
            // A closed connection makes readLine() throw. Work out who closed it.
            if (watchdog.fired()) {
                throw new LlamaCppException(HttpStatus.GATEWAY_TIMEOUT,
                        "llama.cpp sent nothing for " + streamIdleTimeout);
            }
            if (token.isCancelled()) {
                return; // the client left and we closed the stream on purpose
            }
            throw new LlamaCppException(HttpStatus.BAD_GATEWAY, "Stream from llama.cpp broke off", ex);
        } finally {
            watchdog.stop();
        }
    }

    // ---------------- error mapping ----------------

    // llama-server answered with an error status.
    private static LlamaCppException upstreamError(int status, String body) {
        String detail = "llama.cpp returned HTTP " + status + ": " + abbreviate(body);
        if (status == 408 || status == 504) {
            return new LlamaCppException(HttpStatus.GATEWAY_TIMEOUT, detail);
        }
        if (status >= 400 && status < 500) {
            return new LlamaCppException(HttpStatus.BAD_REQUEST, detail); // the request itself was bad; retrying won't help
        }
        return new LlamaCppException(HttpStatus.BAD_GATEWAY, detail);
    }

    // We never got a proper answer. Order matters: HttpConnectTimeoutException IS an HttpTimeoutException.
    private static LlamaCppException transportError(Exception ex) {
        if (causedBy(ex, HttpConnectTimeoutException.class) || causedBy(ex, ConnectException.class)) {
            return new LlamaCppException(HttpStatus.BAD_GATEWAY, "Cannot connect to llama.cpp", ex);
        }
        if (causedBy(ex, HttpTimeoutException.class)) {
            return new LlamaCppException(HttpStatus.GATEWAY_TIMEOUT, "llama.cpp did not answer in time", ex);
        }
        return new LlamaCppException(HttpStatus.BAD_GATEWAY, "Request to llama.cpp failed", ex);
    }

    // Spring wraps low-level exceptions, so walk the cause chain.
    private static boolean causedBy(Throwable ex, Class<? extends Throwable> type) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= MAX_ERROR_DETAIL_CHARS ? text : text.substring(0, MAX_ERROR_DETAIL_CHARS) + "...";
    }

    // ---------------- helper types ----------------

    /** An open streaming response. Closing it drops the connection, which frees the llama.cpp slot. */
    public static final class UpstreamStream implements AutoCloseable {
        private final ClientHttpResponse response;

        private UpstreamStream(ClientHttpResponse response) {
            this.response = response;
        }

        private InputStream body() throws IOException {
            return response.getBody();
        }

        @Override
        public void close() {
            try {
                // Close the raw body, not the response: response.close() drains the body first
                // (for connection reuse), which for an LLM stream means waiting for the whole generation.
                response.getBody().close();
            } catch (IOException ignored) {
                // already closed
            }
        }
    }

    /**
     * Shared between the stream worker and whoever wants the stream stopped
     * (client disconnect, idle watchdog). cancel() may race with attach(): both sides
     * check the other's write, so the connection is always closed exactly when needed.
     */
    public static final class StreamCancellationToken {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile AutoCloseable closeable;

        public void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                AutoCloseable target = closeable;
                if (target != null) {
                    closeQuietly(target);
                }
            }
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        private void attach(AutoCloseable target) {
            this.closeable = target;
            if (cancelled.get()) {
                closeQuietly(target); // cancel() ran before there was anything to close
            }
        }

        private static void closeQuietly(AutoCloseable target) {
            try {
                target.close();
            } catch (Exception ignored) {
                // best effort: we're shutting the stream down anyway
            }
        }
    }

    /** Closes the stream if no line arrives for too long. A blocked readLine() can't time itself out. */
    private static final class IdleWatchdog {
        private final long idleNanos;
        private final AtomicLong lastLineNanos = new AtomicLong(System.nanoTime());
        private final AtomicBoolean fired = new AtomicBoolean(false);
        private final Thread thread;

        IdleWatchdog(Duration idleTimeout, StreamCancellationToken token) {
            this.idleNanos = idleTimeout.toNanos();
            this.thread = Thread.ofVirtual().name("maitre-idle-watchdog").start(() -> watch(token));
        }

        private void watch(StreamCancellationToken token) {
            try {
                while (!token.isCancelled()) {
                    Thread.sleep(WATCHDOG_TICK);
                    if (System.nanoTime() - lastLineNanos.get() > idleNanos) {
                        fired.set(true); // set BEFORE cancelling, so the reader knows why its stream closed
                        token.cancel();
                        return;
                    }
                }
            } catch (InterruptedException e) {
                // stop() was called: the stream ended normally
            }
        }

        void lineArrived() {
            lastLineNanos.set(System.nanoTime());
        }

        boolean fired() {
            return fired.get();
        }

        void stop() {
            thread.interrupt();
        }
    }
}