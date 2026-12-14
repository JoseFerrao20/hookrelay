package io.github.joseferrao20.hookrelay.audit;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record AuditEntryResponse(
    UUID id,
    Instant occurredAt,
    String actor,
    String action,
    String targetType,
    UUID targetId,
    String requestId,
    Map<String, Object> details) {

  static AuditEntryResponse from(AuditEntry e) {
    return new AuditEntryResponse(
        e.getId(),
        e.getOccurredAt(),
        e.getActor(),
        e.getAction(),
        e.getTargetType(),
        e.getTargetId(),
        e.getRequestId(),
        e.getDetails());
  }
}
