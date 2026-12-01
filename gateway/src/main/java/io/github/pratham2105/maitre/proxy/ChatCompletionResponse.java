package io.github.pratham2105.maitre.proxy;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record ChatCompletionResponse(
        String id,
        String object,
        long created,
        String model,
        List<Choice> choices,
        Usage usage
) {
    public record Choice(
            int index,
            AssistantMessage message,
            @JsonProperty("finish_reason") String finishReason
    ) {

    }

    public record AssistantMessage(
            String role,
            String content
    ) {

    }

    public record Usage(
            @JsonProperty("prompt_tokens") int promptTokens,
            @JsonProperty("completion_tokens") int completionTokens,
            @JsonProperty("total_tokens") int totalTokens
    ) {

    }
}
