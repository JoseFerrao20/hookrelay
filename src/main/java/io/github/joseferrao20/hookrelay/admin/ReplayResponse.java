package io.github.joseferrao20.hookrelay.admin;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.UUID;

public record ReplayResponse(UUID eventId, List<Created> deliveries, List<Skipped> skipped) {

  /** {@code replayOf} is serialized as null when the endpoint had no earlier delivery. */
  @JsonInclude(JsonInclude.Include.ALWAYS)
  public record Created(UUID id, UUID endpointId, String status, UUID replayOf) {}

  public record Skipped(UUID endpointId, String reason) {}
}
