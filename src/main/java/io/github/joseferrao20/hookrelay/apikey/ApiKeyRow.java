package io.github.joseferrao20.hookrelay.apikey;

import java.time.Instant;
import java.util.UUID;

/** One {@code api_keys} row. {@code toString} never shows the hash. */
public record ApiKeyRow(
    UUID id,
    String name,
    ApiKeyRole role,
    String keyHash,
    String keyPrefix,
    String description,
    Instant createdAt,
    String createdBy,
    Instant expiresAt,
    Instant revokedAt,
    String revokedBy,
    Instant lastUsedAt) {

  public ApiKeyState state(Instant now) {
    return ApiKeyState.of(revokedAt, expiresAt, now);
  }

  @Override
  public String toString() {
    return "ApiKeyRow[id=" + id + ", name=" + name + ", role=" + role + "]";
  }
}
