package io.github.joseferrao20.hookrelay.admin;

import io.github.joseferrao20.hookrelay.delivery.DeliveryStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;

/** Filter for bulk retry; {@code createdFrom/createdTo} apply to {@code deliveries.created_at}. */
public record BulkRetryRequest(
    @NotNull DeliveryStatus status,
    UUID endpointId,
    String eventType,
    Instant createdFrom,
    Instant createdTo,
    @Min(1) @Max(10000) Integer limit,
    Boolean dryRun) {

  public int limitOrDefault() {
    return limit == null ? 1000 : limit;
  }

  public boolean isDryRun() {
    return dryRun != null && dryRun;
  }
}
