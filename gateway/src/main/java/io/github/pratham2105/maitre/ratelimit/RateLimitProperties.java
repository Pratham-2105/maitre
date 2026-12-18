package io.github.pratham2105.maitre.ratelimit;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("maitre.rate-limit")
public record RateLimitProperties(boolean enabled, @Positive int capacity, @Positive double refillPerSecond) {
}