package io.github.pratham2105.maitre;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/**
 * A stand-in for llama-server that answers instantly with fixed replies, so the full gateway
 * can be tested on machines without a GPU (CI). Uses only the JDK's built-in HTTP server.
 */
final class FakeLlamaServer {

    private static final String COMPLETION = """
            {"id":"fake-1","object":"chat.completion","created":1,"model":"fake",\
            "choices":[{"index":0,"message":{"role":"assistant","content":"Hello from fake llama"},\
            "finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":4,"total_tokens":9}}""";

    // Same shape as llama.cpp: a role-only first chunk, tokens, a final chunk with exact timings, [DONE].
    private static final String STREAM = """
            data: {"choices":[{"index":0,"delta":{"role":"assistant","content":null}}]}

            data: {"choices":[{"index":0,"delta":{"content":"Hello"}}]}

            data: {"choices":[{"index":0,"delta":{"content":" there"}}]}

            data: {"choices":[{"index":0,"finish_reason":"stop","delta":{}}],"timings":{"cache_n":0,"prompt_n":5,"predicted_n":2}}

            data: [DONE]

            """;

    private final HttpServer server;

    private FakeLlamaServer(HttpServer server) {
        this.server = server;
    }

    static FakeLlamaServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); // port 0 = any free port
            FakeLlamaServer fake = new FakeLlamaServer(server);
            server.createContext("/v1/chat/completions", fake::handle);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.start();
            return fake;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        boolean stream = body.contains("\"stream\":true");
        byte[] reply = (stream ? STREAM : COMPLETION).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", stream ? "text/event-stream" : "application/json");
        exchange.sendResponseHeaders(200, reply.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(reply);
        }
    }
}