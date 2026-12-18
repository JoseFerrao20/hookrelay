package io.github.joseferrao20.hookrelay.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** The E10 configuration rules: optional {@code api-keys}, the cache TTL and the no-leak rule. */
class SecurityPropertiesApiKeysTest {

  @Configuration
  @EnableConfigurationProperties(SecurityProperties.class)
  static class Config {}

  private static final String ENC = Base64.getEncoder().encodeToString(new byte[32]);
  private static final String KEY = "k".repeat(32);
  private static final String SECRET_KEY = "super-secret-key-0123456789-0123456789-xyz";

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(Config.class)
          .withPropertyValues("hookrelay.security.secret-encryption-key=" + ENC);

  @Test
  void adminKeysAloneAreEnough() {
    runner
        .withPropertyValues("hookrelay.security.admin-api-keys=ops:" + KEY)
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              assertThat(ctx.getBean(SecurityProperties.class).apiKeys()).isEmpty();
            });
  }

  @Test
  void emptyApiKeysWithAdminKeysStarts() {
    runner
        .withPropertyValues(
            "hookrelay.security.api-keys=", "hookrelay.security.admin-api-keys=ops:" + KEY)
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              assertThat(ctx.getBean(SecurityProperties.class).apiKeys()).isEmpty();
            });
  }

  @Test
  void noConfigurationKeyAtAllFailsWithTheDocumentedMessage() {
    for (String[] props :
        new String[][] {
          {}, {"hookrelay.security.api-keys=", "hookrelay.security.admin-api-keys="},
        }) {
      runner
          .withPropertyValues(props)
          .run(
              ctx ->
                  assertThat(ctx)
                      .getFailure()
                      .hasStackTraceContaining(
                          "configure at least one API key (hookrelay.security.api-keys or"
                              + " hookrelay.security.admin-api-keys)"));
    }
  }

  @Test
  void cacheTtlDefaultsToTenSecondsAndBlankMeansUnset() {
    runner
        .withPropertyValues("hookrelay.security.api-keys=" + KEY)
        .run(
            ctx ->
                assertThat(ctx.getBean(SecurityProperties.class).apiKeyCacheTtl())
                    .isEqualTo(Duration.ofSeconds(10)));
    runner
        .withPropertyValues(
            "hookrelay.security.api-keys=" + KEY, "hookrelay.security.api-key-cache-ttl=")
        .run(
            ctx ->
                assertThat(ctx.getBean(SecurityProperties.class).apiKeyCacheTtl())
                    .isEqualTo(Duration.ofSeconds(10)));
  }

  @Test
  void cacheTtlAcceptsZeroAndDurationsButNotNegativeValues() {
    runner
        .withPropertyValues(
            "hookrelay.security.api-keys=" + KEY, "hookrelay.security.api-key-cache-ttl=0")
        .run(
            ctx ->
                assertThat(ctx.getBean(SecurityProperties.class).apiKeyCacheTtl())
                    .isEqualTo(Duration.ZERO));
    runner
        .withPropertyValues(
            "hookrelay.security.api-keys=" + KEY, "hookrelay.security.api-key-cache-ttl=30s")
        .run(
            ctx ->
                assertThat(ctx.getBean(SecurityProperties.class).apiKeyCacheTtl())
                    .isEqualTo(Duration.ofSeconds(30)));
    runner
        .withPropertyValues(
            "hookrelay.security.api-keys=" + KEY, "hookrelay.security.api-key-cache-ttl=-1s")
        .run(ctx -> assertThat(ctx).hasFailed());
  }

  @Test
  void noFailureMessageContainsAKey() {
    runner
        .withPropertyValues(
            "hookrelay.security.api-keys=a:" + SECRET_KEY + ",a:" + SECRET_KEY + "x")
        .run(
            ctx ->
                assertThat(ctx)
                    .getFailure()
                    .satisfies(e -> assertThat(stack(e)).doesNotContain(SECRET_KEY)));
    runner
        .withPropertyValues(
            "hookrelay.security.api-keys=" + SECRET_KEY,
            "hookrelay.security.admin-api-keys=" + SECRET_KEY)
        .run(
            ctx ->
                assertThat(ctx)
                    .getFailure()
                    .satisfies(e -> assertThat(stack(e)).doesNotContain(SECRET_KEY)));
    runner
        .withPropertyValues("hookrelay.security.api-keys=short-" + "s".repeat(10))
        .run(
            ctx ->
                assertThat(ctx)
                    .getFailure()
                    .satisfies(e -> assertThat(stack(e)).doesNotContain("short-ssss")));
  }

  private static String stack(Throwable t) {
    StringBuilder sb = new StringBuilder();
    for (Throwable c = t; c != null; c = c.getCause()) {
      sb.append(c.getMessage()).append('\n');
    }
    return sb.toString();
  }
}
