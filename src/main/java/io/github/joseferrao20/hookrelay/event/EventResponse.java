package io.github.joseferrao20.hookrelay.event;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record EventResponse(
    UUID id,
    String eventType,
    JsonNode payload,
    String idempotencyKey,
    Instant createdAt,
    List<EventDeliveryResponse> deliveries) {}
