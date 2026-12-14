package io.github.joseferrao20.hookrelay.admin;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;

/** Replay window on {@code events.created_at}, {@code [from, to)}. */
public record RecoverRequest(
    @NotNull Instant from,
    @NotNull Instant to,
    Boolean onlyFailed,
    @Min(1) @Max(10000) Integer limit,
    Boolean dryRun) {

  public boolean onlyFailedOrDefault() {
    return onlyFailed == null || onlyFailed;
  }

  public int limitOrDefault() {
    return limit == null ? 1000 : limit;
  }

  public boolean isDryRun() {
    return dryRun != null && dryRun;
  }
}
