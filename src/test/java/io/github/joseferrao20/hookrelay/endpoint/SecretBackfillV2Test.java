package io.github.joseferrao20.hookrelay.endpoint;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.common.EncryptionKeyring;
import io.github.joseferrao20.hookrelay.common.SecretCipher;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "hookrelay.dispatch.enabled=false",
      "hookrelay.security.secret-encryption-keys=k2:AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=",
      "hookrelay.security.secret-encryption-primary-key-id=k2",
    })
class SecretBackfillV2Test {

  @Autowired SecretBackfill backfill;
  @Autowired SecretCipher cipher;
  @Autowired EndpointRepository endpoints;
  @Autowired JdbcTemplate jdbc;

  @Test
  void backfillLeavesV2ValuesUntouchedAndStillEncryptsPlaintext() {
    jdbc.execute("TRUNCATE endpoint_event_types, endpoints CASCADE");
    UUID v2 = UUID.randomUUID();
    endpoints.save(
        new Endpoint(
            v2,
            "http://localhost:1/x",
            null,
            cipher.encrypt(v2, "s"),
            true,
            Set.of("*"),
            Instant.now()));
    jdbc.update(
        "UPDATE endpoints SET previous_secret = ? WHERE id = ?", cipher.encrypt(v2, "p"), v2);
    String secretBefore =
        jdbc.queryForObject("SELECT secret FROM endpoints WHERE id = ?", String.class, v2);
    String previousBefore =
        jdbc.queryForObject("SELECT previous_secret FROM endpoints WHERE id = ?", String.class, v2);
    assertThat(secretBefore).startsWith("v2:k2:");

    UUID plain = UUID.randomUUID();
    endpoints.save(
        new Endpoint(
            plain, "http://localhost:1/y", null, "whsec_plain", true, Set.of("*"), Instant.now()));

    assertThat(backfill.encryptPlaintextSecrets()).isEqualTo(1);

    assertThat(jdbc.queryForObject("SELECT secret FROM endpoints WHERE id = ?", String.class, v2))
        .isEqualTo(secretBefore);
    assertThat(
            jdbc.queryForObject(
                "SELECT previous_secret FROM endpoints WHERE id = ?", String.class, v2))
        .isEqualTo(previousBefore);
    String encrypted =
        jdbc.queryForObject("SELECT secret FROM endpoints WHERE id = ?", String.class, plain);
    assertThat(encrypted).startsWith("v2:k2:");
    assertThat(cipher.decrypt(plain, encrypted)).isEqualTo("whsec_plain");
    // nothing is left to do
    assertThat(backfill.encryptPlaintextSecrets()).isZero();
    assertThat(EncryptionKeyring.isValidId("k2")).isTrue();
    assertThat(List.of(SecretCipher.keyIdOf(secretBefore))).containsExactly("k2");
  }
}
