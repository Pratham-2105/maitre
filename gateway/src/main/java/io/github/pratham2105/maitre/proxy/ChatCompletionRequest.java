package io.github.pratham2105.maitre.proxy;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;

/**
 * The OpenAI-style body a client sends to POST /v1/chat/completions.
 * The same object is forwarded to llama-server, so JSON names must match the wire
 * format exactly (snake_case). Unknown fields are dropped: v0.1 supports the fields
 * our clients and benchmarks use. Add more here when needed.
 */
@JsonInclude(JsonInclude.Include.NON_NULL) // fields the client didn't set are left out, so llama-server uses its own defaults
public record ChatCompletionRequest(
        @NotBlank String model,
        @NotEmpty List<@Valid ChatMessage> messages,
        Boolean stream,

        // Hard cap on generated tokens. The re-label run and the rate limiter (M5) depend on it.
        @JsonProperty("max_tokens") @Positive Integer maxTokens,

        // Sampling settings. Ranges follow the OpenAI API, so nonsense is rejected
        // here, before it waits in the queue and occupies a GPU slot.
        @DecimalMin("0.0") @DecimalMax("2.0") Double temperature,
        @JsonProperty("top_p") @DecimalMin("0.0") @DecimalMax("1.0") Double topP,
        @JsonProperty("top_k") @PositiveOrZero Integer topK,                  // llama.cpp extension
        @JsonProperty("min_p") @DecimalMin("0.0") @DecimalMax("1.0") Double minP, // llama.cpp extension
        @JsonProperty("presence_penalty") @DecimalMin("-2.0") @DecimalMax("2.0") Double presencePenalty
) {

    public record ChatMessage(
            @NotBlank String role,
            @NotBlank String content
    ) {
    }

    public boolean isStreaming() {
        return Boolean.TRUE.equals(stream);
    }
}