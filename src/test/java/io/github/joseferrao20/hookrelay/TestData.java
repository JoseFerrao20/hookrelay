package io.github.joseferrao20.hookrelay;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Raw-SQL row helpers for tests that need rows in specific states and ages. */
public final class TestData {

  private TestData() {}

  public static void clean(JdbcTemplate jdbc) {
    jdbc.execute(
        "TRUNCATE audit_log, delivery_attempts, deliveries, events, endpoint_event_types,"
            + " endpoints CASCADE");
  }

  public static UUID endpoint(JdbcTemplate jdbc, Instant deletedAt) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO endpoints (id, url, secret, enabled, created_at, updated_at, deleted_at)"
            + " VALUES (?, 'http://localhost/x', 'secret', true, now(), now(), ?)",
        id,
        deletedAt == null ? null : Timestamp.from(deletedAt));
    return id;
  }

  public static UUID event(JdbcTemplate jdbc, Instant createdAt) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO events (id, event_type, payload, idempotency_key, created_at)"
            + " VALUES (?, 'a.b', '{}'::jsonb, ?, ?)",
        id,
        id.toString(),
        Timestamp.from(createdAt));
    return id;
  }

  /** Inserts a delivery due now (next_attempt_at one minute ago) unless replayOf is given. */
  public static UUID delivery(
      JdbcTemplate jdbc,
      UUID eventId,
      UUID endpointId,
      String status,
      Instant createdAt,
      Instant nextAttemptAt,
      UUID replayOf) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO deliveries (id, event_id, endpoint_id, status, attempt_count, next_attempt_at,
                                created_at, updated_at, version, attempt_offset, replay_of)
        VALUES (?, ?, ?, ?, 0, ?, ?, ?, 0, 0, ?)
        """,
        id,
        eventId,
        endpointId,
        status,
        Timestamp.from(nextAttemptAt),
        Timestamp.from(createdAt),
        Timestamp.from(createdAt),
        replayOf);
    return id;
  }

  public static void attempt(JdbcTemplate jdbc, UUID deliveryId, Instant startedAt) {
    jdbc.update(
        "INSERT INTO delivery_attempts (id, delivery_id, attempt_number, outcome, started_at,"
            + " duration_ms) VALUES (?, ?, 1, 'SUCCEEDED', ?, 5)",
        UUID.randomUUID(),
        deliveryId,
        Timestamp.from(startedAt));
  }

  public static void audit(JdbcTemplate jdbc, Instant occurredAt) {
    jdbc.update(
        "INSERT INTO audit_log (id, occurred_at, actor, action, target_type)"
            + " VALUES (?, ?, 'admin', 'x', 'delivery')",
        UUID.randomUUID(),
        Timestamp.from(occurredAt));
  }
}
