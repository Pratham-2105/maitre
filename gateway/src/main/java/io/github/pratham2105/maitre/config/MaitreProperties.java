package io.github.pratham2105.maitre.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Typed view of the maitre.* settings in application.yaml.
 * Bound and checked once at startup, so a bad value stops the app before it serves traffic.
 */
@Validated
@ConfigurationProperties(prefix = "maitre")
public record MaitreProperties(@NotNull @Valid LlamaCppProperties llamaCpp) {

    public record LlamaCppProperties(
            @NotBlank String baseUrl,
            @Min(1) int slots,
            @NotNull Duration connectTimeout,      // TCP connect to llama-server
            @NotNull Duration firstTokenTimeout,   // streaming: until llama-server starts answering
            @NotNull Duration streamIdleTimeout,   // streaming: max silence between two lines
            @NotNull Duration completionTimeout    // non-streaming: the whole answer
    ) {
        public LlamaCppProperties {
            requirePositive(connectTimeout, "connect-timeout");
            requirePositive(firstTokenTimeout, "first-token-timeout");
            requirePositive(streamIdleTimeout, "stream-idle-timeout");
            requirePositive(completionTimeout, "completion-timeout");
        }

        // A zero or negative timeout would mean "never wait" or "wait forever" depending on
        // the library, and both are bugs. null is left to @NotNull, which reports it clearly.
        private static void requirePositive(Duration value, String name) {
            if (value != null && (value.isZero() || value.isNegative())) {
                throw new IllegalArgumentException(
                        "maitre.llama-cpp." + name + " must be positive, got " + value);
            }
        }
    }
}