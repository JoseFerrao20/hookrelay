package io.github.joseferrao20.hookrelay.common;

import io.github.joseferrao20.hookrelay.security.SecurityProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM encryption of endpoint secrets at rest.
 *
 * <p>Stored forms: {@code v1:<b64>} (legacy key) and {@code v2:<keyId>:<b64>}, where {@code b64} is
 * {@code base64(nonce12 || ciphertext || tag16)}. The nonce is random per value and the endpoint id
 * is bound as additional authenticated data, so a ciphertext copied to another row does not
 * decrypt.
 */
@Component
public class SecretCipher {

  public static final String PREFIX = "v1:";
  public static final String PREFIX_V2 = "v2:";

  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final EncryptionKeyring keyring;

  @Autowired
  public SecretCipher(SecurityProperties props) {
    this(props.keyring());
  }

  public SecretCipher(EncryptionKeyring keyring) {
    this.keyring = keyring;
  }

  /** A cipher with only the legacy key (id {@code v1}); {@code base64Key} is 32 bytes in Base64. */
  public SecretCipher(String base64Key) {
    this(EncryptionKeyring.of(base64Key, List.of(), null));
  }

  public static boolean isEncrypted(String stored) {
    return stored != null && (stored.startsWith(PREFIX) || stored.startsWith(PREFIX_V2));
  }

  /**
   * The key id a stored value names ({@code v1} for the legacy format), or null if not encrypted.
   */
  public static String keyIdOf(String stored) {
    if (stored == null) {
      return null;
    }
    if (stored.startsWith(PREFIX)) {
      return EncryptionKeyring.LEGACY_ID;
    }
    if (stored.startsWith(PREFIX_V2)) {
      int colon = stored.indexOf(':', PREFIX_V2.length());
      return colon < 0 ? null : stored.substring(PREFIX_V2.length(), colon);
    }
    return null;
  }

  public String primaryKeyId() {
    return keyring.primaryId();
  }

  /** Configured key ids, sorted. */
  public List<String> keyIds() {
    return keyring.ids();
  }

  public boolean isPrimary(String stored) {
    return keyring.primaryId().equals(keyIdOf(stored));
  }

  public String encrypt(UUID endpointId, String plaintext) {
    byte[] nonce = new byte[NONCE_BYTES];
    RANDOM.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, keyring.primaryKey(), new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(aad(endpointId));
      byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
      byte[] out = new byte[NONCE_BYTES + ciphertext.length];
      System.arraycopy(nonce, 0, out, 0, NONCE_BYTES);
      System.arraycopy(ciphertext, 0, out, NONCE_BYTES, ciphertext.length);
      String b64 = Base64.getEncoder().encodeToString(out);
      return EncryptionKeyring.LEGACY_ID.equals(keyring.primaryId())
          ? PREFIX + b64
          : PREFIX_V2 + keyring.primaryId() + ":" + b64;
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Could not encrypt secret", e);
    }
  }

  /**
   * @throws IllegalArgumentException if the value is not in a stored format, names a key id that is
   *     not configured, was tampered with, or belongs to another endpoint. The message may name the
   *     key id but never contains the value.
   */
  public String decrypt(UUID endpointId, String stored) {
    if (!isEncrypted(stored)) {
      throw new IllegalArgumentException("Secret is not in an encrypted format (v1 or v2)");
    }
    String keyId = keyIdOf(stored);
    SecretKeySpec key = keyId == null ? null : keyring.key(keyId);
    if (key == null) {
      throw new IllegalArgumentException(
          "Secret uses encryption key id "
              + (EncryptionKeyring.isValidId(keyId) ? "'" + keyId + "'" : "<malformed>")
              + " which is not configured");
    }
    int start =
        stored.startsWith(PREFIX) ? PREFIX.length() : PREFIX_V2.length() + keyId.length() + 1;
    try {
      byte[] in = Base64.getDecoder().decode(stored.substring(start));
      if (in.length < NONCE_BYTES + TAG_BITS / 8) {
        throw new IllegalArgumentException("Encrypted secret is too short");
      }
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, in, 0, NONCE_BYTES));
      cipher.updateAAD(aad(endpointId));
      byte[] plain = cipher.doFinal(in, NONCE_BYTES, in.length - NONCE_BYTES);
      return new String(plain, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new IllegalArgumentException("Could not decrypt secret (corrupt or wrong key/id)");
    }
  }

  private static byte[] aad(UUID endpointId) {
    return endpointId.toString().getBytes(StandardCharsets.UTF_8);
  }
}
