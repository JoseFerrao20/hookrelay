package io.github.joseferrao20.hookrelay.apikey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.joseferrao20.hookrelay.HookrelayApplication;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** Starts the application against databases that already hold keys that clash with the config. */
class ApiKeyStartupCheckTest {

  private static final String CONFIG_KEY = "config-key-0123456789-0123456789-abcdef";
  private static final String ADMIN_KEY = "admin-key-0123456789-0123456789-abcdefgh";
  private static final String ENC = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";

  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");
  static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:3-management");

  @BeforeAll
  static void start() {
    postgres.start();
    rabbit.start();
  }

  @AfterAll
  static void stop() {
    rabbit.stop();
    postgres.stop();
  }

  private static ConfigurableApplicationContext run(String... extra) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--server.port=0",
                "--hookrelay.dispatch.enabled=false",
                "--hookrelay.security.secret-encryption-key=" + ENC,
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.rabbitmq.host=" + rabbit.getHost(),
                "--spring.rabbitmq.port=" + rabbit.getAmqpPort(),
                "--spring.rabbitmq.username=" + rabbit.getAdminUsername(),
                "--spring.rabbitmq.password=" + rabbit.getAdminPassword()));
    for (String e : extra) {
      args.add("--" + e);
    }
    return new SpringApplicationBuilder(HookrelayApplication.class)
        .run(args.toArray(String[]::new));
  }

  private static void sql(String sql, Object... args) throws SQLException {
    try (Connection c =
            DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setObject(i + 1, args[i]);
      }
      ps.execute();
    }
  }

  private static void insertKey(String name, String hash) throws SQLException {
    sql(
        "INSERT INTO api_keys (id, name, role, key_hash, key_prefix, created_at, created_by)"
            + " VALUES (?, ?, 'API', ?, 'hrk_xxxxxx', now(), 'test')",
        UUID.randomUUID(),
        name,
        hash);
  }

  @Test
  void clashesBetweenConfigurationAndDatabaseStopStartup() throws Exception {
    String apiKeys = "hookrelay.security.api-keys=billing:" + CONFIG_KEY;
    String adminKeys = "hookrelay.security.admin-api-keys=root:" + ADMIN_KEY;

    // first start creates the schema; a clean database starts fine
    run(apiKeys, adminKeys).close();

    // same name in the database
    insertKey("billing", ApiKeyMaterial.hash("hrk_" + "z".repeat(43)));
    assertThatThrownBy(() -> run(apiKeys, adminKeys))
        .hasStackTraceContaining(
            "API key name 'billing' is used both in configuration and in the database. Rename"
                + " the configured key; see docs/runbooks/ApiKeyManagement.md")
        .satisfies(e -> assertThat(stack(e)).doesNotContain(CONFIG_KEY).doesNotContain(ADMIN_KEY));

    // a different name does not clash by name
    try (ConfigurableApplicationContext ctx =
        run("hookrelay.security.api-keys=other:" + CONFIG_KEY, adminKeys)) {
      assertThat(ctx.isRunning()).isTrue();
    }

    // same key in the database (any name)
    sql("DELETE FROM api_keys");
    insertKey("stored-copy", ApiKeyMaterial.hash(ADMIN_KEY));
    assertThatThrownBy(() -> run(apiKeys, adminKeys))
        .hasStackTraceContaining(
            "A configured API key (name 'root') is also stored in the database. Remove it from"
                + " configuration; see docs/runbooks/ApiKeyManagement.md")
        .satisfies(
            e ->
                assertThat(stack(e))
                    .doesNotContain(CONFIG_KEY)
                    .doesNotContain(ADMIN_KEY)
                    .doesNotContain(ApiKeyMaterial.hash(ADMIN_KEY)));

    sql("DELETE FROM api_keys");
    try (ConfigurableApplicationContext ctx = run(apiKeys, adminKeys)) {
      assertThat(ctx.isRunning()).isTrue();
    }
  }

  @Test
  void anEmptyApiKeysListWithAdminKeysStartsAndNoKeysAtAllFails() {
    try (ConfigurableApplicationContext ctx =
        run(
            "hookrelay.security.api-keys=",
            "hookrelay.security.admin-api-keys=root:" + ADMIN_KEY)) {
      assertThat(ctx.isRunning()).isTrue();
      assertThat(
              ctx.getBean(io.github.joseferrao20.hookrelay.security.SecurityProperties.class)
                  .apiKeyCacheTtl())
          .isEqualTo(java.time.Duration.ofSeconds(10));
    }
    assertThatThrownBy(
            () -> run("hookrelay.security.api-keys=", "hookrelay.security.admin-api-keys="))
        .hasStackTraceContaining(
            "configure at least one API key (hookrelay.security.api-keys or"
                + " hookrelay.security.admin-api-keys)");
  }

  private static String stack(Throwable t) {
    StringBuilder sb = new StringBuilder();
    for (Throwable c = t; c != null; c = c.getCause()) {
      sb.append(c.getMessage()).append('\n');
    }
    return sb.toString();
  }
}
