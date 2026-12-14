package io.github.joseferrao20.hookrelay.retention;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("hookrelay.retention")
public record RetentionProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("1h") @NotNull Duration interval,
    @DefaultValue("30d") @NotNull Duration events,
    @DefaultValue("365d") @NotNull Duration audit,
    @DefaultValue("1000") @Min(1) int batchSize,
    @DefaultValue("100") @Min(1) int maxBatchesPerRun) {}
