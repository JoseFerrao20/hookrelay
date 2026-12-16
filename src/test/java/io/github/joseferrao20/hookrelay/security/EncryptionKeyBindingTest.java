package io.github.joseferrao20.hookrelay.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.common.EncryptionKeyring;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class EncryptionKeyBindingTest {

  @Configuration
  @EnableConfigurationProperties(SecurityProperties.class)
  static class Config {}

  private static String key(int fill) {
    byte[] b = new byte[32];
    Arrays.fill(b, (byte) fill);
    return Base64.getEncoder().encodeToString(b);
  }

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(Config.class)
          .withPropertyValues("hookrelay.security.api-keys=" + "a".repeat(32));

  @Test
  void emptyKeysAndPrimaryStringsBehaveAsUnset() {
    runner
        .withPropertyValues(
            "hookrelay.security.secret-encryption-key=" + key(1),
            "hookrelay.security.secret-encryption-keys=",
            "hookrelay.security.secret-encryption-primary-key-id=")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              EncryptionKeyring ring = ctx.getBean(SecurityProperties.class).keyring();
              assertThat(ring.ids()).containsExactly("v1");
              assertThat(ring.primaryId()).isEqualTo("v1");
            });
  }

  @Test
  void legacyKeyIsOptionalWhenTheListIsSet() {
    runner
        .withPropertyValues(
            "hookrelay.security.secret-encryption-keys=k2:" + key(2) + ",k3:" + key(3),
            "hookrelay.security.secret-encryption-primary-key-id=k3")
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              EncryptionKeyring ring = ctx.getBean(SecurityProperties.class).keyring();
              assertThat(ring.ids()).containsExactly("k2", "k3");
              assertThat(ring.primaryId()).isEqualTo("k3");
            });
  }

  @Test
  void emptyKeysWithoutLegacyKeyFailsWithTheKeyringMessage() {
    runner
        .withPropertyValues(
            "hookrelay.security.secret-encryption-keys=",
            "hookrelay.security.secret-encryption-primary-key-id=")
        .run(
            ctx -> {
              assertThat(ctx).hasFailed();
              assertThat(ctx)
                  .getFailure()
                  .hasStackTraceContaining("configure at least one secret encryption key");
            });
  }

  @Test
  void bindingFailuresNeverEchoKeyMaterial() {
    String k = key(2);
    runner
        .withPropertyValues(
            "hookrelay.security.secret-encryption-key=" + key(1),
            "hookrelay.security.secret-encryption-keys=k2:" + k + ",k3:" + k)
        .run(
            ctx -> {
              assertThat(ctx).hasFailed();
              assertThat(ctx).getFailure().hasStackTraceContaining("same key material");
              assertThat(ctx.getStartupFailure().getMessage()).doesNotContain(k);
            });
  }
}
