package io.github.pratham2105.maitre.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "maitre")
public record MaitreProperties(
        @NotNull @Valid LlamaCppProperties llamaCpp
) {
    public record LlamaCppProperties(
            @NotBlank String baseUrl,
            @Min(1) int slots
    ) {
    }
}