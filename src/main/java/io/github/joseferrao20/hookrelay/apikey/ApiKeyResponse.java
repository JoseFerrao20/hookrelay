package io.github.joseferrao20.hookrelay.apikey;

import java.time.Instant;
import java.util.UUID;

/** Key representation. It never holds the key or its hash. */
public record ApiKeyResponse(
    UUID id,
    String name,
    String role,
    String prefix,
    String description,
    ApiKeyState state,
    Instant createdAt,
    String createdBy,
    Instant expiresAt,
    Instant revokedAt,
    String revokedBy,
    Instant lastUsedAt) {

  static ApiKeyResponse from(ApiKeyRow r, Instant now) {
    return new ApiKeyResponse(
        r.id(),
        r.name(),
        r.role().name(),
        r.keyPrefix(),
        r.description(),
        r.state(now),
        r.createdAt(),
        r.createdBy(),
        r.expiresAt(),
        r.revokedAt(),
        r.revokedBy(),
        r.lastUsedAt());
  }
}
