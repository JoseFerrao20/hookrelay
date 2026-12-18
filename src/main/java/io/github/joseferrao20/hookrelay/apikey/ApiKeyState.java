package io.github.joseferrao20.hookrelay.apikey;

import java.time.Instant;

/** Derived at read time; only {@code ACTIVE} keys authenticate. */
public enum ApiKeyState {
  ACTIVE,
  EXPIRED,
  REVOKED;

  public static ApiKeyState of(Instant revokedAt, Instant expiresAt, Instant now) {
    if (revokedAt != null) {
      return REVOKED;
    }
    if (expiresAt != null && !expiresAt.isAfter(now)) {
      return EXPIRED;
    }
    return ACTIVE;
  }
}
