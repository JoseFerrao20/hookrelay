package io.github.joseferrao20.hookrelay.limits;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("hookrelay.limits")
public record LimitsProperties(
    @DefaultValue Api api, @DefaultValue("262144") @Min(1) long maxBodyBytes) {

  public record Api(
      @DefaultValue("true") boolean enabled,
      @DefaultValue("100") @Positive double rate,
      @DefaultValue("200") @Min(1) int burst) {}
}
