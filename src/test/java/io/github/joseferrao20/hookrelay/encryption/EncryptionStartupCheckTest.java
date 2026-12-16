package io.github.joseferrao20.hookrelay.encryption;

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

/** Starts the application against a database that already holds values under a given key id. */
class EncryptionStartupCheckTest {

  private static final String K2 = "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=";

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

  private static void insertEndpoint(String secret, String previous) throws SQLException {
    sql(
        "INSERT INTO endpoints (id, url, secret, previous_secret, enabled, created_at, updated_at)"
            + " VALUES (?, 'http://localhost:1/x', ?, ?, true, now(), now())",
        UUID.randomUUID(),
        secret,
        previous);
  }

  @Test
  void unconfiguredKeyIdsStopStartupAndConfiguredOnesStartNormally() throws Exception {
    // first start creates the schema
    run().close();

    insertEndpoint("v2:k2:AAAA", "v1:AAAA");
    insertEndpoint("v2:ghost:AAAA", "v2:k2:AAAA");
    sql("UPDATE endpoints SET deleted_at = now() WHERE secret = 'v2:ghost:AAAA'");

    // k2 and ghost are not configured; v1 is (soft-deleted rows and previous_secret count too)
    assertThatThrownBy(() -> run())
        .hasStackTraceContaining(
            "3 stored endpoint secret value(s) use encryption key id(s) [ghost, k2] that are"
                + " not configured. Add the key(s) back before starting; see"
                + " docs/runbooks/EncryptionKeyRotation.md");

    // k2 configured now: only ghost is missing
    assertThatThrownBy(() -> run("hookrelay.security.secret-encryption-keys=k2:" + K2))
        .hasStackTraceContaining(
            "1 stored endpoint secret value(s) use encryption key id(s) [ghost] that are not"
                + " configured");

    sql("DELETE FROM endpoints WHERE secret = 'v2:ghost:AAAA'");
    try (ConfigurableApplicationContext ctx =
        run("hookrelay.security.secret-encryption-keys=k2:" + K2)) {
      assertThat(ctx.isRunning()).isTrue();
    }
  }
}
