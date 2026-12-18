package io.github.joseferrao20.hookrelay.security;

import io.github.joseferrao20.hookrelay.apikey.ApiKeyLookup;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Optional;

/**
 * Checks API keys against SHA-256 digests; the plaintext keys are not kept in memory. Configuration
 * keys come first, then database keys.
 */
public class ApiKeyAuthenticator {

  /** Who a valid key belongs to. */
  public record Principal(String name, boolean admin) {}

  private record Digest(byte[] digest, Principal principal) {}

  private final List<Digest> digests;
  private final ApiKeyLookup databaseKeys;

  public ApiKeyAuthenticator(List<ApiKeys.Entry> entries) {
    this(entries, null);
  }

  /** {@code databaseKeys} may be null: then only configuration keys authenticate. */
  public ApiKeyAuthenticator(List<ApiKeys.Entry> entries, ApiKeyLookup databaseKeys) {
    this.databaseKeys = databaseKeys;
    this.digests =
        entries.stream()
            .map(e -> new Digest(sha256(e.key()), new Principal(e.name(), e.admin())))
            .toList();
  }

  /** Constant-time per comparison; every configured key is always compared. */
  public Optional<Principal> authenticate(String candidate) {
    if (candidate == null || candidate.isEmpty()) {
      return Optional.empty();
    }
    byte[] candidateDigest = sha256(candidate);
    Principal match = null;
    for (Digest d : digests) {
      if (MessageDigest.isEqual(d.digest(), candidateDigest)) {
        match = d.principal();
      }
    }
    if (match != null) {
      return Optional.of(match);
    }
    return databaseKeys == null ? Optional.empty() : databaseKeys.authenticate(candidate);
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
