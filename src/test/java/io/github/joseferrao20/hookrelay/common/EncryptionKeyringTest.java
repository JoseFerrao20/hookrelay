package io.github.joseferrao20.hookrelay.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EncryptionKeyringTest {

  static String key(int fill) {
    byte[] b = new byte[32];
    Arrays.fill(b, (byte) fill);
    return Base64.getEncoder().encodeToString(b);
  }

  private static final String LEGACY = key(1);
  private static final String K2 = key(2);
  private static final String K3 = key(3);

  /** A v1 value produced by the 0.2.0 code: key bytes 0..31, fixed id and plaintext. */
  private static final String V1_VECTOR_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";

  private static final UUID V1_VECTOR_ID = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
  private static final String V1_VECTOR =
      "v1:ZGVmZ2hpamtsbW5vP3OtAxq2MPdGBzu3rAAJiS2w4Si7DRKM8saDTPYL68JWpQ==";

  private static void assertRejected(
      String legacy, List<String> keys, String primary, String expectedMessagePart) {
    assertThatThrownBy(() -> EncryptionKeyring.of(legacy, keys, primary))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(expectedMessagePart)
        .satisfies(
            e -> {
              for (String secret : List.of(LEGACY, K2, K3)) {
                assertThat(e.getMessage()).doesNotContain(secret);
                assertThat(String.valueOf(e.getCause())).doesNotContain(secret);
              }
            });
  }

  @Test
  void v1AndV2RoundTrip() {
    UUID id = UUID.randomUUID();
    SecretCipher v1 = new SecretCipher(EncryptionKeyring.of(LEGACY, List.of("k2:" + K2), null));
    SecretCipher v2 = new SecretCipher(EncryptionKeyring.of(LEGACY, List.of("k2:" + K2), "k2"));
    String stored1 = v1.encrypt(id, "whsec_a");
    String stored2 = v2.encrypt(id, "whsec_a");
    assertThat(stored1).matches("^v1:[A-Za-z0-9+/=]+$");
    assertThat(stored2).matches("^v2:k2:[A-Za-z0-9+/=]+$").doesNotContain("whsec_a");
    // every configured key decrypts, whichever is primary
    for (SecretCipher c : List.of(v1, v2)) {
      assertThat(c.decrypt(id, stored1)).isEqualTo("whsec_a");
      assertThat(c.decrypt(id, stored2)).isEqualTo("whsec_a");
    }
    assertThat(SecretCipher.isEncrypted(stored1)).isTrue();
    assertThat(SecretCipher.isEncrypted(stored2)).isTrue();
    assertThat(SecretCipher.keyIdOf(stored1)).isEqualTo("v1");
    assertThat(SecretCipher.keyIdOf(stored2)).isEqualTo("k2");
    assertThat(SecretCipher.isEncrypted("plain")).isFalse();
  }

  @Test
  void v2LayoutIsNonceCiphertextTag() {
    SecretCipher c = new SecretCipher(EncryptionKeyring.of(null, List.of("k2:" + K2), "k2"));
    String stored = c.encrypt(UUID.randomUUID(), "abcd");
    assertThat(Base64.getDecoder().decode(stored.substring("v2:k2:".length())))
        .hasSize(12 + 4 + 16);
    // maximum length stays within VARCHAR(255)
    String longId = "a".repeat(32);
    SecretCipher longCipher =
        new SecretCipher(EncryptionKeyring.of(null, List.of(longId + ":" + K2), longId));
    assertThat(longCipher.encrypt(UUID.randomUUID(), "x".repeat(64)).length()).isLessThan(255);
  }

  @Test
  void v1ValueFromThe020CodeStillDecrypts() {
    SecretCipher legacyOnly = new SecretCipher(V1_VECTOR_KEY);
    assertThat(legacyOnly.decrypt(V1_VECTOR_ID, V1_VECTOR)).isEqualTo("whsec_fixed_vector");
    // also when the legacy key is one of several and another key is primary
    SecretCipher rotated =
        new SecretCipher(EncryptionKeyring.of(V1_VECTOR_KEY, List.of("k2:" + K2), "k2"));
    assertThat(rotated.decrypt(V1_VECTOR_ID, V1_VECTOR)).isEqualTo("whsec_fixed_vector");
  }

  @Test
  void primaryV1WritesTheLegacyFormat() {
    SecretCipher c = new SecretCipher(V1_VECTOR_KEY);
    UUID id = UUID.randomUUID();
    String stored = c.encrypt(id, "whsec_x");
    assertThat(stored).startsWith("v1:").matches("^v1:[A-Za-z0-9+/=]+$");
    // byte-for-byte the 0.2.0 layout: base64(nonce12 || ciphertext || tag16)
    assertThat(Base64.getDecoder().decode(stored.substring(3))).hasSize(12 + 7 + 16);
  }

  @Test
  void unknownKeyIdWrongAadAndTamperingFail() {
    UUID id = UUID.randomUUID();
    SecretCipher a = new SecretCipher(EncryptionKeyring.of(LEGACY, List.of("k2:" + K2), "k2"));
    String stored = a.encrypt(id, "whsec_abc");

    SecretCipher withoutK2 = new SecretCipher(LEGACY);
    assertThatThrownBy(() -> withoutK2.decrypt(id, stored))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("'k2'")
        .hasMessageNotContaining("whsec_abc")
        .hasMessageNotContaining(stored.substring(6));

    assertThatThrownBy(() -> a.decrypt(UUID.randomUUID(), stored))
        .isInstanceOf(IllegalArgumentException.class);

    byte[] raw = Base64.getDecoder().decode(stored.substring("v2:k2:".length()));
    raw[raw.length / 2] ^= 0x01;
    String tampered = "v2:k2:" + Base64.getEncoder().encodeToString(raw);
    assertThatThrownBy(() -> a.decrypt(id, tampered))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining("whsec_abc");

    // a ciphertext relabelled with another configured key id does not decrypt
    String relabelled = "v1:" + stored.substring("v2:k2:".length());
    assertThatThrownBy(() -> a.decrypt(id, relabelled))
        .isInstanceOf(IllegalArgumentException.class);

    for (String bad : List.of("v2:", "v2:k2", "v2:k2:", "v2::AAAA", "v2:K2:AAAA", "v3:k2:AAAA")) {
      assertThatThrownBy(() -> a.decrypt(id, bad)).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void ruleKeyringMustNotBeEmpty() {
    assertRejected(null, List.of(), null, "configure at least one secret encryption key");
    assertRejected("  ", List.of(" ", ""), null, "configure at least one secret encryption key");
  }

  @Test
  void ruleKeysMustBeBase64Of32Bytes() {
    assertRejected("not base64 !!", List.of(), null, "not valid Base64");
    assertRejected(Base64.getEncoder().encodeToString(new byte[16]), List.of(), null, "32 bytes");
    assertRejected(LEGACY, List.of("k2:not base64 !!"), null, "key id k2");
    assertRejected(
        LEGACY,
        List.of("k2:" + Base64.getEncoder().encodeToString(new byte[31])),
        null,
        "32 bytes");
    assertRejected(LEGACY, List.of("k2"), null, "<id>:<base64");
  }

  @Test
  void ruleIdsMatchThePatternAndAreUnique() {
    for (String id : List.of("K2", "-a", "a_b", "a".repeat(33), "")) {
      assertRejected(LEGACY, List.of(id + ":" + K2), null, "invalid key id");
    }
    assertRejected(LEGACY, List.of("v1:" + K2), null, "reserved");
    assertRejected(null, List.of("k2:" + K2, "k2:" + K3), "k2", "duplicate");
  }

  @Test
  void ruleSameKeyBytesUnderTwoIdsIsRejected() {
    assertRejected(null, List.of("k2:" + K2, "k3:" + K2), "k2", "same key material");
    assertRejected(K2, List.of("k2:" + K2), null, "same key material");
  }

  @Test
  void rulePrimaryMustBeInTheKeyring() {
    assertRejected(LEGACY, List.of("k2:" + K2), "k9", "not in the keyring");
    assertRejected(null, List.of("k2:" + K2), null, "not in the keyring");
    // a primary id that is really a pasted key is not echoed
    assertRejected(LEGACY, List.of(), K3, "not in the keyring");
  }

  @Test
  void validKeyringsAreAccepted() {
    EncryptionKeyring r =
        EncryptionKeyring.of(LEGACY, List.of("k3:" + K3, " ", "k2:" + K2), " k2 ");
    assertThat(r.ids()).containsExactly("k2", "k3", "v1");
    assertThat(r.primaryId()).isEqualTo("k2");
    assertThat(EncryptionKeyring.of(null, List.of("k2:" + K2), "k2").ids()).containsExactly("k2");
    assertThat(EncryptionKeyring.of(LEGACY, null, "").primaryId()).isEqualTo("v1");
  }
}
