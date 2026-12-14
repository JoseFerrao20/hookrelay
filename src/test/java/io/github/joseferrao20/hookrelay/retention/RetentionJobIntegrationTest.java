package io.github.joseferrao20.hookrelay.retention;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestData;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "hookrelay.dispatch.enabled=false",
      "hookrelay.retention.batch-size=2",
      "hookrelay.retention.max-batches-per-run=100",
    })
class RetentionJobIntegrationTest {

  @Autowired JdbcTemplate jdbc;
  @Autowired RetentionJob job;
  @Autowired DataSource dataSource;
  @Autowired MeterRegistry registry;

  private final Instant old = Instant.now().minus(Duration.ofDays(40));
  private final Instant young = Instant.now().minus(Duration.ofDays(1));

  @BeforeEach
  void clean() {
    TestData.clean(jdbc);
  }

  private long count(String table) {
    return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
  }

  private double metric(String type) {
    var c = registry.find("hookrelay.retention.deleted").tag("type", type).counter();
    return c == null ? 0 : c.count();
  }

  @Test
  void oldFinishedEventsGoWithDeliveriesAttemptsAndReplays() {
    UUID endpoint = TestData.endpoint(jdbc, null);
    double events0 = metric("events");
    double deliveries0 = metric("deliveries");
    double attempts0 = metric("attempts");
    for (int i = 0; i < 5; i++) {
      UUID event = TestData.event(jdbc, old);
      UUID original = TestData.delivery(jdbc, event, endpoint, "DEAD", old, old, null);
      TestData.attempt(jdbc, original, old);
      TestData.delivery(jdbc, event, endpoint, "SUCCEEDED", old, old, original);
    }
    RetentionJob.Result r = job.run();
    assertThat(r.events()).isEqualTo(5);
    assertThat(r.deliveries()).isEqualTo(10);
    assertThat(r.attempts()).isEqualTo(5);
    assertThat(count("events")).isZero();
    assertThat(count("deliveries")).isZero();
    assertThat(count("delivery_attempts")).isZero();
    assertThat(metric("events") - events0).isEqualTo(5);
    assertThat(metric("deliveries") - deliveries0).isEqualTo(10);
    assertThat(metric("attempts") - attempts0).isEqualTo(5);
  }

  @Test
  void pendingFailedAndYoungEventsAreKept() {
    UUID endpoint = TestData.endpoint(jdbc, null);
    UUID pending = TestData.event(jdbc, old);
    TestData.delivery(jdbc, pending, endpoint, "PENDING", old, old, null);
    UUID failed = TestData.event(jdbc, old);
    TestData.delivery(jdbc, failed, endpoint, "FAILED", old, old, null);
    UUID mixed = TestData.event(jdbc, old);
    UUID dead = TestData.delivery(jdbc, mixed, endpoint, "DEAD", old, old, null);
    TestData.delivery(jdbc, mixed, endpoint, "PENDING", old, old, dead);
    UUID youngEvent = TestData.event(jdbc, young);
    TestData.delivery(jdbc, youngEvent, endpoint, "SUCCEEDED", young, young, null);

    RetentionJob.Result r = job.run();
    assertThat(r.events()).isZero();
    assertThat(count("events")).isEqualTo(4);
    assertThat(count("deliveries")).isEqualTo(5);
  }

  @Test
  void softDeletedEndpointsArePurgedOnlyWhenUnreferenced() {
    UUID referenced = TestData.endpoint(jdbc, old);
    UUID free = TestData.endpoint(jdbc, old);
    UUID recentlyDeleted = TestData.endpoint(jdbc, young);
    UUID live = TestData.endpoint(jdbc, null);
    jdbc.update("INSERT INTO endpoint_event_types (endpoint_id, event_type) VALUES (?, '*')", free);
    UUID young1 = TestData.event(jdbc, young);
    TestData.delivery(jdbc, young1, referenced, "SUCCEEDED", young, young, null);

    assertThat(job.run().endpoints()).isEqualTo(1);
    assertThat(count("endpoints")).isEqualTo(3);
    assertThat(count("endpoint_event_types")).isZero();

    // once the delivery is gone (event ages out), the endpoint is purged by a later run
    jdbc.update("UPDATE events SET created_at = ?", java.sql.Timestamp.from(old));
    job.run();
    assertThat(count("endpoints")).isEqualTo(2);
    assertThat(jdbc.queryForList("SELECT id FROM endpoints", UUID.class))
        .containsExactlyInAnyOrder(recentlyDeleted, live);
  }

  @Test
  void auditRowsAgeOutByTheirOwnRetention() {
    TestData.audit(jdbc, Instant.now().minus(Duration.ofDays(400)));
    TestData.audit(jdbc, Instant.now().minus(Duration.ofDays(100)));
    TestData.audit(jdbc, Instant.now());
    double before = metric("audit");
    assertThat(job.run().audit()).isEqualTo(1);
    assertThat(count("audit_log")).isEqualTo(2);
    assertThat(metric("audit") - before).isEqualTo(1);
  }

  @Test
  void secondConcurrentRunDeletesNothing() throws Exception {
    TestData.event(jdbc, old);
    try (Connection other = dataSource.getConnection()) {
      other.setAutoCommit(false);
      try (var st = other.createStatement()) {
        st.execute("SELECT pg_advisory_xact_lock(7316001)");
        RetentionJob.Result r = job.run();
        assertThat(r.events() + r.endpoints() + r.audit()).isZero();
        assertThat(count("events")).isEqualTo(1);
      } finally {
        other.rollback();
      }
    }
    assertThat(job.run().events()).isEqualTo(1);
  }
}
