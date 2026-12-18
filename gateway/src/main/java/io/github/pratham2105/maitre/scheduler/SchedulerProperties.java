package io.github.pratham2105.maitre.scheduler;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("maitre.scheduler")
public record SchedulerProperties(@Min(1) int maxQueue, @NotNull Duration maxWait) {
}