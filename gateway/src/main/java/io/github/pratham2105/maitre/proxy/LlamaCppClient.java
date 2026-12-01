package io.github.pratham2105.maitre.proxy;

import io.github.pratham2105.maitre.config.MaitreProperties;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class LlamaCppClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(120);

    private final RestClient restClient;

    public LlamaCppClient(MaitreProperties properties) {
        HttpClient jdkHttpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(jdkHttpClient);
        requestFactory.setReadTimeout(READ_TIMEOUT);

        this.restClient = RestClient.builder()
                .baseUrl(properties.llamaCpp().baseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    public ChatCompletionResponse chatCompletion(ChatCompletionRequest request) {
        try {
            ChatCompletionResponse response = restClient.post()
                    .uri("/v1/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(ChatCompletionResponse.class);

            if (response == null) {
                throw new LlamaCppException(
                        HttpStatus.BAD_GATEWAY,
                        "Empty response body received from upstream llama.cpp"
                );
            }
            return response;
        } catch (LlamaCppException ex) {
            throw ex;
        } catch (RestClientResponseException ex) {
            throw new LlamaCppException(
                    HttpStatus.BAD_GATEWAY,
                    "Upstream llama.cpp returned status " + ex.getStatusCode().value(),
                    ex
            );
        } catch (RestClientException ex) {
            if (isTimeout(ex)) {
                throw new LlamaCppException(
                        HttpStatus.GATEWAY_TIMEOUT,
                        "Timed out waiting for response from upstream llama.cpp",
                        ex
                );
            }
            throw new LlamaCppException(
                    HttpStatus.BAD_GATEWAY,
                    "Failed to reach upstream llama.cpp: " + ex.getMessage(),
                    ex
            );
        }
    }

    private boolean isTimeout(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof HttpTimeoutException || current instanceof java.net.SocketTimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}