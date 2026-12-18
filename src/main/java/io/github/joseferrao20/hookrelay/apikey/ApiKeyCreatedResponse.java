package io.github.joseferrao20.hookrelay.apikey;

import java.time.Instant;
import java.util.UUID;

/** Create response: the key representation plus the plaintext key, shown exactly once. */
public record ApiKeyCreatedResponse(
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
    Instant lastUsedAt,
    String key) {

  static ApiKeyCreatedResponse from(ApiKeyResponse r, String key) {
    return new ApiKeyCreatedResponse(
        r.id(),
        r.name(),
        r.role(),
        r.prefix(),
        r.description(),
        r.state(),
        r.createdAt(),
        r.createdBy(),
        r.expiresAt(),
        r.revokedAt(),
        r.revokedBy(),
        r.lastUsedAt(),
        key);
  }

  @Override
  public String toString() {
    return "ApiKeyCreatedResponse[id=" + id + ", name=" + name + "]";
  }
}
