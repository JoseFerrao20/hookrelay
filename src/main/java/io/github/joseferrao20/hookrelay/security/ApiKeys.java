package io.github.joseferrao20.hookrelay.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Parses configured API key entries ({@code key} or {@code name:key}). */
public final class ApiKeys {

  static final Pattern NAME = Pattern.compile("^[a-z0-9][a-z0-9-]{0,39}$");
  static final int MIN_KEY_LENGTH = 32;

  /** One configured key. The plaintext is only used to hash it; {@code toString} hides it. */
  public record Entry(String name, String key, boolean admin) {
    @Override
    public String toString() {
      return "Entry[name=" + name + ", admin=" + admin + "]";
    }
  }

  private ApiKeys() {}

  /**
   * Parses both lists. Fails with {@link IllegalArgumentException} (messages never contain a key)
   * for a short key, a duplicate name or a key that appears twice.
   */
  public static List<Entry> parse(List<String> apiKeys, List<String> adminApiKeys) {
    List<Entry> entries = new ArrayList<>();
    Set<String> names = new HashSet<>();
    Set<String> keys = new HashSet<>();
    for (boolean admin : new boolean[] {false, true}) {
      List<String> source = admin ? adminApiKeys : apiKeys;
      if (source == null) {
        continue;
      }
      for (String raw : source) {
        Entry e = parseOne(raw, admin);
        if (!names.add(e.name())) {
          throw new IllegalArgumentException("Duplicate API key name '" + e.name() + "'");
        }
        if (!keys.add(e.key())) {
          throw new IllegalArgumentException(
              "The same API key is configured twice (name '" + e.name() + "')");
        }
        entries.add(e);
      }
    }
    return entries;
  }

  static Entry parseOne(String raw, boolean admin) {
    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("API key must not be blank");
    }
    String entry = raw.trim();
    String name = null;
    String key = entry;
    int colon = entry.indexOf(':');
    if (colon > 0 && NAME.matcher(entry.substring(0, colon)).matches()) {
      name = entry.substring(0, colon);
      key = entry.substring(colon + 1);
    }
    if (key.length() < MIN_KEY_LENGTH) {
      throw new IllegalArgumentException(
          "API key"
              + (name != null ? " '" + name + "'" : "")
              + " must be at least "
              + MIN_KEY_LENGTH
              + " characters");
    }
    return new Entry(name != null ? name : fingerprintName(key), key, admin);
  }

  /** {@code key-<first 8 hex chars of sha256(key)>}. */
  public static String fingerprintName(String key) {
    try {
      byte[] d = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
      return "key-" + HexFormat.of().formatHex(d).substring(0, 8);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
