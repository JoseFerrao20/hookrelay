package io.github.joseferrao20.hookrelay.admin;

import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.ADMIN_BEARER;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.joseferrao20.hookrelay.common.SecretCipher;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.endpoint.EndpointRepository;
import io.github.joseferrao20.hookrelay.event.Event;
import io.github.joseferrao20.hookrelay.event.EventRepository;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Shared data helpers for the admin and replay integration tests. */
abstract class AdminTestBase {

  @Autowired protected MockMvc mvc;
  @Autowired protected ObjectMapper json;
  @Autowired protected JdbcTemplate jdbc;
  @Autowired protected EndpointRepository endpoints;
  @Autowired protected EventRepository events;
  @Autowired protected SecretCipher cipher;

  @BeforeEach
  void cleanDatabase() {
    jdbc.execute(
        "TRUNCATE audit_log, delivery_attempts, deliveries, events, endpoint_event_types,"
            + " endpoints CASCADE");
  }

  protected Endpoint endpoint(String url, boolean enabled, String... types) {
    UUID id = UUID.randomUUID();
    return endpoints.save(
        new Endpoint(
            id,
            url,
            null,
            cipher.encrypt(id, "secret"),
            enabled,
            Set.of(types.length == 0 ? new String[] {"*"} : types),
            Instant.now()));
  }

  protected Endpoint deletedEndpoint(String url) {
    Endpoint e = endpoint(url, true);
    e.markDeleted(Instant.now());
    return endpoints.save(e);
  }

  protected Event event(String type, Instant createdAt) throws Exception {
    JsonNode payload = json.readTree("{\"orderId\":42,\"card\":\"4111-secret-payload\"}");
    return events.save(new Event(type, payload, null, createdAt));
  }

  /** Inserts a delivery row directly in the given state, created at {@code createdAt}. */
  protected UUID delivery(
      Event event, Endpoint endpoint, String status, int attemptCount, Instant createdAt) {
    UUID id = UUID.randomUUID();
    // a second delivery of the same (event, endpoint) must be a replay of the first one
    List<UUID> earlier =
        jdbc.queryForList(
            "SELECT id FROM deliveries WHERE event_id = ? AND endpoint_id = ? ORDER BY created_at",
            UUID.class,
            event.getId(),
            endpoint.getId());
    jdbc.update(
        """
        INSERT INTO deliveries (id, event_id, endpoint_id, status, attempt_count, next_attempt_at,
                                created_at, updated_at, version, attempt_offset, replay_of)
        VALUES (?, ?, ?, ?, ?, now() + interval '1 hour', ?, ?, 0, 0, ?)
        """,
        id,
        event.getId(),
        endpoint.getId(),
        status,
        attemptCount,
        java.sql.Timestamp.from(createdAt),
        java.sql.Timestamp.from(createdAt),
        earlier.isEmpty() ? null : earlier.get(0));
    return id;
  }

  protected String statusOf(UUID deliveryId) {
    return jdbc.queryForObject(
        "SELECT status FROM deliveries WHERE id = ?", String.class, deliveryId);
  }

  protected MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder b) {
    return b.header(HttpHeaders.AUTHORIZATION, ADMIN_BEARER);
  }

  protected MockHttpServletRequestBuilder postJson(String path, String body) {
    return post(path).contentType(MediaType.APPLICATION_JSON).content(body);
  }

  protected MockHttpServletRequestBuilder postEmpty(String path) {
    return post(path);
  }

  protected int auditCount(String action) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM audit_log WHERE action = ?", Integer.class, action);
  }
}
