package io.github.joseferrao20.hookrelay.apikey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Generation, hashing and format checks for database API keys. A key is {@code hrk_} plus the
 * unpadded base64url encoding of 32 random bytes (47 characters). A fast hash is enough to store it
 * because the key has 256 bits of entropy.
 */
public final class ApiKeyMaterial {

  public static final String PREFIX = "hrk_";
  public static final int KEY_LENGTH = 47;
  public static final int DISPLAY_PREFIX_LENGTH = 10;

  private static final SecureRandom RANDOM = new SecureRandom();

  private ApiKeyMaterial() {}

  /** A new random key. */
  public static String generate() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /** Lowercase hex SHA-256 of the full key. */
  public static String hash(String key) {
    try {
      byte[] d = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(d);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The first 10 characters, safe to show and log. */
  public static String displayPrefix(String key) {
    return key.substring(0, DISPLAY_PREFIX_LENGTH);
  }

  /** Whether a bearer value can be a database key; anything else skips the database lookup. */
  public static boolean looksLikeDatabaseKey(String candidate) {
    return candidate != null && candidate.length() == KEY_LENGTH && candidate.startsWith(PREFIX);
  }
}
