package io.github.pratham2105.maitre.proxy;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;

import java.util.List;

public record ChatCompletionRequest(
        @NotBlank String model,
        @NotEmpty List<@Valid ChatMessage> messages,
        Boolean stream,
        @Positive Integer maxTokens,
        Double temperature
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
