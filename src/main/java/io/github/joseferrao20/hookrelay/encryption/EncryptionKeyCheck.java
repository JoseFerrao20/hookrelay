package io.github.joseferrao20.hookrelay.encryption;

import io.github.joseferrao20.hookrelay.common.SecretCipher;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Refuses to start when a stored secret uses a key id that is not configured. Called by {@code
 * SecretBackfill} right after it ran, so it has the same timing (after Flyway, before the RabbitMQ
 * listeners and the poller).
 */
@Component
public class EncryptionKeyCheck {

  private final EncryptionKeyUsage usage;
  private final SecretCipher cipher;

  public EncryptionKeyCheck(EncryptionKeyUsage usage, SecretCipher cipher) {
    this.usage = usage;
    this.cipher = cipher;
  }

  /**
   * @throws IllegalStateException if any stored value uses an unconfigured key id
   */
  public void verify() {
    List<String> configured = cipher.keyIds();
    long total = 0;
    java.util.TreeSet<String> missing = new java.util.TreeSet<>();
    for (Map.Entry<String, Long> e : usage.countByKeyId().entrySet()) {
      if (!configured.contains(e.getKey())) {
        missing.add(e.getKey());
        total += e.getValue();
      }
    }
    if (!missing.isEmpty()) {
      throw new IllegalStateException(
          total
              + " stored endpoint secret value(s) use encryption key id(s) "
              + missing
              + " that are not configured. Add the key(s) back before starting; see"
              + " docs/runbooks/EncryptionKeyRotation.md");
    }
  }
}
