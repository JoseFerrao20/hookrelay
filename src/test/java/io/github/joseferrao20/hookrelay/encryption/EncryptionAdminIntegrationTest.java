package io.github.joseferrao20.hookrelay.encryption;

import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.ADMIN_BEARER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.joseferrao20.hookrelay.TestAuthConfiguration;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.common.EncryptionKeyring;
import io.github.joseferrao20.hookrelay.common.SecretCipher;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.endpoint.EndpointRepository;
import io.github.joseferrao20.hookrelay.observability.MetricsSampler;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@Import({TestcontainersConfiguration.class, TestAuthConfiguration.class})
@SpringBootTest(
    properties = {
      "hookrelay.dispatch.enabled=false",
      "hookrelay.observability.sample-interval=1h",
      "hookrelay.security.secret-encryption-keys=k2:AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=,"
          + "k3:AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM=",
      "hookrelay.security.secret-encryption-primary-key-id=k2",
    })
@AutoConfigureMockMvc
class EncryptionAdminIntegrationTest {

  static final String K3 = "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM=";
  // the legacy key from src/test/resources/config/application.yml
  static final String LEGACY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";

  static String key(int fill) {
    byte[] b = new byte[32];
    Arrays.fill(b, (byte) fill);
    return Base64.getEncoder().encodeToString(b);
  }

  private final SecretCipher asV1 = new SecretCipher(LEGACY);
  private final SecretCipher asK3 =
      new SecretCipher(EncryptionKeyring.of(null, List.of("k3:" + K3), "k3"));

  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired EndpointRepository endpoints;
  @Autowired SecretCipher cipher;
  @Autowired MetricsSampler sampler;
  @Autowired MeterRegistry registry;

  @BeforeEach
  void clean() {
    jdbc.execute("TRUNCATE audit_log, endpoint_event_types, endpoints CASCADE");
  }

  /** Inserts an endpoint with the given stored values; returns its id. */
  private UUID endpoint(SecretCipher secretCipher, String plain, SecretCipher previousCipher) {
    UUID id = UUID.randomUUID();
    endpoints.save(
        new Endpoint(
            id,
            "http://localhost:1/x",
            null,
            secretCipher.encrypt(id, plain),
            true,
            Set.of("*"),
            Instant.now()));
    if (previousCipher != null) {
      jdbc.update(
          "UPDATE endpoints SET previous_secret = ? WHERE id = ?",
          previousCipher.encrypt(id, plain + "_old"),
          id);
    }
    return id;
  }

  private void softDelete(UUID id) {
    jdbc.update("UPDATE endpoints SET deleted_at = now() WHERE id = ?", id);
  }

  private String column(UUID id, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM endpoints WHERE id = ?", String.class, id);
  }

  @Test
  void authIs401Without401Key403ForNormalKeyAnd200ForAdmin() throws Exception {
    for (String path : List.of("/api/v1/admin/encryption")) {
      mvc.perform(
              get(path)
                  .header(
                      HttpHeaders.AUTHORIZATION, "Bearer wrong-key-wrong-key-wrong-key-0123456789"))
          .andExpect(status().isUnauthorized());
      mvc.perform(get(path)).andExpect(status().isForbidden());
      mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
          .andExpect(status().isOk());
    }
    String reencrypt = "/api/v1/admin/encryption/reencrypt";
    mvc.perform(
            post(reencrypt)
                .header(
                    HttpHeaders.AUTHORIZATION, "Bearer wrong-key-wrong-key-wrong-key-0123456789"))
        .andExpect(status().isUnauthorized());
    mvc.perform(post(reencrypt)).andExpect(status().isForbidden());
    mvc.perform(post(reencrypt).header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
        .andExpect(status().isOk());
  }

  @Test
  void statusBodyIsPinnedAndCountsBothColumnsAndSoftDeletedRows() throws Exception {
    // empty database
    mvc.perform(get("/api/v1/admin/encryption").header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    {"primaryKeyId":"k2","configuredKeyIds":["k2","k3","v1"],
                     "storedValues":[],"pendingReencryption":0}
                    """,
                    true));

    endpoint(cipher, "a", null); // k2
    endpoint(cipher, "b", asV1); // k2 + v1 (previous)
    UUID deleted = endpoint(asV1, "c", asK3); // v1 + k3 (previous), soft-deleted
    softDelete(deleted);
    endpoint(asK3, "d", null); // k3

    mvc.perform(get("/api/v1/admin/encryption").header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    {"primaryKeyId":"k2","configuredKeyIds":["k2","k3","v1"],
                     "storedValues":[
                       {"keyId":"k2","configured":true,"count":2},
                       {"keyId":"k3","configured":true,"count":2},
                       {"keyId":"v1","configured":true,"count":2}],
                     "pendingReencryption":4}
                    """,
                    true));
  }

  @Test
  void reencryptMovesOnlyValuesNotUnderThePrimaryAndIsIdempotent() throws Exception {
    UUID alreadyPrimary = endpoint(cipher, "keep", null);
    String primaryBefore = column(alreadyPrimary, "secret");
    UUID legacy = endpoint(asV1, "legacy-secret", asV1);
    UUID k3 = endpoint(asK3, "k3-secret", asK3);
    UUID deleted = endpoint(asV1, "deleted-secret", null);
    softDelete(deleted);

    mvc.perform(
            post("/api/v1/admin/encryption/reencrypt")
                .header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    {"primaryKeyId":"k2","reencrypted":5,"skipped":0,"failed":0,
                     "pendingReencryption":0}
                    """,
                    true));

    assertThat(column(alreadyPrimary, "secret")).isEqualTo(primaryBefore);
    for (UUID id : List.of(legacy, k3, deleted)) {
      assertThat(column(id, "secret")).startsWith("v2:k2:");
    }
    assertThat(column(legacy, "previous_secret")).startsWith("v2:k2:");
    assertThat(column(k3, "previous_secret")).startsWith("v2:k2:");
    // plaintext secrets are unchanged, so webhook signatures stay identical
    assertThat(cipher.decrypt(legacy, column(legacy, "secret"))).isEqualTo("legacy-secret");
    assertThat(cipher.decrypt(legacy, column(legacy, "previous_secret")))
        .isEqualTo("legacy-secret_old");
    assertThat(cipher.decrypt(k3, column(k3, "secret"))).isEqualTo("k3-secret");
    assertThat(cipher.decrypt(deleted, column(deleted, "secret"))).isEqualTo("deleted-secret");

    mvc.perform(
            post("/api/v1/admin/encryption/reencrypt")
                .header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    {"primaryKeyId":"k2","reencrypted":0,"skipped":0,"failed":0,
                     "pendingReencryption":0}
                    """,
                    true));
  }

  @Test
  void reencryptWorksAcrossSeveralBatches() throws Exception {
    for (int i = 0; i < 250; i++) {
      endpoint(asV1, "s" + i, null);
    }
    mvc.perform(
            post("/api/v1/admin/encryption/reencrypt")
                .header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    "{\"reencrypted\":250,\"skipped\":0,\"failed\":0,\"pendingReencryption\":0}"));
  }

  @Test
  void undecryptableValueIsCountedAsFailedAndLeftAlone() throws Exception {
    UUID good = endpoint(asV1, "good", null);
    UUID bad = endpoint(asV1, "bad", null);
    // a value that is under a configured key id but corrupt
    String corrupt = "v1:" + Base64.getEncoder().encodeToString(new byte[40]);
    jdbc.update("UPDATE endpoints SET secret = ? WHERE id = ?", corrupt, bad);

    mvc.perform(
            post("/api/v1/admin/encryption/reencrypt")
                .header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    {"primaryKeyId":"k2","reencrypted":1,"skipped":0,"failed":1,
                     "pendingReencryption":1}
                    """,
                    true));
    assertThat(column(bad, "secret")).isEqualTo(corrupt);
    assertThat(column(good, "secret")).startsWith("v2:k2:");
  }

  @Test
  void auditEntryAndCounterAreWritten() throws Exception {
    endpoint(asV1, "a", null);
    mvc.perform(
            post("/api/v1/admin/encryption/reencrypt")
                .header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
        .andExpect(status().isOk());
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_log WHERE action = 'encryption.reencrypt'"
                    + " AND details->>'primaryKeyId' = 'k2' AND (details->>'reencrypted')::int = 1"
                    + " AND (details->>'failed')::int = 0",
                Integer.class))
        .isEqualTo(1);
    assertThat(
            registry
                .get("hookrelay.admin.operations")
                .tag("action", "encryption.reencrypt")
                .counter()
                .count())
        .isGreaterThanOrEqualTo(1.0);
  }

  @Test
  void gaugeReportsStoredValuesPerKeyIdAndDroppedIdsDisappear() throws Exception {
    endpoint(asV1, "a", asV1);
    endpoint(cipher, "b", null);
    sampler.sample();
    assertThat(registry.get("hookrelay.encryption.secrets").tag("key_id", "v1").gauge().value())
        .isEqualTo(2.0);
    assertThat(registry.get("hookrelay.encryption.secrets").tag("key_id", "k2").gauge().value())
        .isEqualTo(1.0);

    mvc.perform(
            post("/api/v1/admin/encryption/reencrypt")
                .header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER))
        .andExpect(status().isOk());
    sampler.sample();
    assertThat(registry.find("hookrelay.encryption.secrets").tag("key_id", "v1").gauge()).isNull();
    assertThat(registry.get("hookrelay.encryption.secrets").tag("key_id", "k2").gauge().value())
        .isEqualTo(3.0);
  }
}
