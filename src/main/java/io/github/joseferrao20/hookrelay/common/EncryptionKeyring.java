package io.github.joseferrao20.hookrelay.common;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import javax.crypto.spec.SecretKeySpec;

/**
 * The set of AES-256 keys that can decrypt stored endpoint secrets, plus the id of the primary key
 * that encrypts new values. Built and validated from configuration; no message or exception ever
 * contains key material.
 */
public final class EncryptionKeyring {

  /** Id of the legacy {@code secret-encryption-key} property. */
  public static final String LEGACY_ID = "v1";

  private static final Pattern ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{0,31}$");
  private static final int KEY_BYTES = 32;

  private final Map<String, SecretKeySpec> keys;
  private final String primaryId;

  private EncryptionKeyring(Map<String, SecretKeySpec> keys, String primaryId) {
    this.keys = keys;
    this.primaryId = primaryId;
  }

  public static boolean isValidId(String id) {
    return id != null && ID_PATTERN.matcher(id).matches();
  }

  /**
   * @param legacyKey Base64 of the legacy key (id {@code v1}); blank counts as unset
   * @param entries {@code <id>:<base64>} items; blank items are ignored
   * @param primaryKeyId blank means {@code v1}
   * @throws IllegalStateException on any violation, with a message that never holds key material
   */
  public static EncryptionKeyring of(String legacyKey, List<String> entries, String primaryKeyId) {
    Map<String, byte[]> raw = new LinkedHashMap<>();
    try {
      if (legacyKey != null && !legacyKey.isBlank()) {
        raw.put(
            LEGACY_ID, decode(legacyKey, "hookrelay.security.secret-encryption-key", LEGACY_ID));
      }
      int position = 0;
      for (String entry : entries == null ? List.<String>of() : entries) {
        if (entry == null || entry.isBlank()) {
          continue;
        }
        position++;
        int colon = entry.indexOf(':');
        if (colon < 0) {
          throw new IllegalStateException(
              "hookrelay.security.secret-encryption-keys entry "
                  + position
                  + " must have the form <id>:<base64 of 32 bytes>");
        }
        String id = entry.substring(0, colon).trim();
        if (!isValidId(id)) {
          throw new IllegalStateException(
              "hookrelay.security.secret-encryption-keys entry "
                  + position
                  + " has an invalid key id; ids match [a-z0-9][a-z0-9-]{0,31}");
        }
        if (LEGACY_ID.equals(id)) {
          throw new IllegalStateException(
              "key id 'v1' is reserved for hookrelay.security.secret-encryption-key and cannot be"
                  + " used in hookrelay.security.secret-encryption-keys");
        }
        if (raw.containsKey(id)) {
          throw new IllegalStateException("duplicate encryption key id '" + id + "'");
        }
        raw.put(
            id,
            decode(
                entry.substring(colon + 1),
                "hookrelay.security.secret-encryption-keys entry for key id '" + id + "'",
                id));
      }
      if (raw.isEmpty()) {
        throw new IllegalStateException(
            "configure at least one secret encryption key"
                + " (hookrelay.security.secret-encryption-key or"
                + " hookrelay.security.secret-encryption-keys)");
      }
      List<String> ids = new ArrayList<>(raw.keySet());
      for (int i = 0; i < ids.size(); i++) {
        for (int j = i + 1; j < ids.size(); j++) {
          if (MessageDigest.isEqual(raw.get(ids.get(i)), raw.get(ids.get(j)))) {
            throw new IllegalStateException(
                "encryption key ids '"
                    + ids.get(i)
                    + "' and '"
                    + ids.get(j)
                    + "' have the same key material; this is almost always a copy-paste error");
          }
        }
      }
      String primary =
          primaryKeyId == null || primaryKeyId.isBlank() ? LEGACY_ID : primaryKeyId.trim();
      if (!raw.containsKey(primary)) {
        throw new IllegalStateException(
            "hookrelay.security.secret-encryption-primary-key-id "
                + (isValidId(primary) ? "'" + primary + "' " : "")
                + "is not in the keyring; configured key ids: "
                + new TreeSet<>(raw.keySet()));
      }
      Map<String, SecretKeySpec> keys = new LinkedHashMap<>();
      raw.forEach((id, bytes) -> keys.put(id, new SecretKeySpec(bytes, "AES")));
      return new EncryptionKeyring(keys, primary);
    } finally {
      raw.values().forEach(b -> Arrays.fill(b, (byte) 0));
    }
  }

  private static byte[] decode(String base64, String what, String id) {
    byte[] bytes;
    try {
      bytes = java.util.Base64.getDecoder().decode(base64.trim());
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException(
          what
              + " (key id "
              + id
              + ") is not valid Base64; generate one with 'openssl rand -base64 32'");
    }
    if (bytes.length != KEY_BYTES) {
      Arrays.fill(bytes, (byte) 0);
      throw new IllegalStateException(
          what
              + " (key id "
              + id
              + ") must be the Base64 of exactly 32 bytes (AES-256); generate one with"
              + " 'openssl rand -base64 32'");
    }
    return bytes;
  }

  public String primaryId() {
    return primaryId;
  }

  public SecretKeySpec primaryKey() {
    return keys.get(primaryId);
  }

  /** The key for {@code id}, or null if it is not configured. */
  public SecretKeySpec key(String id) {
    return keys.get(id);
  }

  public boolean contains(String id) {
    return keys.containsKey(id);
  }

  /** Configured key ids, sorted. */
  public List<String> ids() {
    return new ArrayList<>(new TreeSet<>(keys.keySet()));
  }
}
