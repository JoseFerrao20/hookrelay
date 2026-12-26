package io.github.joseferrao20.hookrelay.observability;

import io.github.joseferrao20.hookrelay.dispatch.DispatchConfig;
import io.github.joseferrao20.hookrelay.encryption.EncryptionKeyUsage;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Refreshes the backlog, due and queue gauges on a fixed interval. The gauges read plain {@link
 * AtomicLong}s, so a scrape never queries Postgres or RabbitMQ. Runs even when dispatch is
 * disabled.
 */
@Component
public class MetricsSampler {

  private static final Logger log = LoggerFactory.getLogger(MetricsSampler.class);

  private final JdbcTemplate jdbc;
  private final AmqpAdmin admin;
  private final Clock clock;
  private final EncryptionKeyUsage keyUsage;
  private final MultiGauge encryptionSecrets;

  private final AtomicLong pending = new AtomicLong();
  private final AtomicLong failed = new AtomicLong();
  private final AtomicLong due = new AtomicLong();
  private final AtomicLong oldestDueAgeSeconds = new AtomicLong();
  private final AtomicLong workQueue = new AtomicLong();
  private final AtomicLong dlq = new AtomicLong();
  private final AtomicLong keysActive = new AtomicLong();
  private final AtomicLong keysExpired = new AtomicLong();
  private final AtomicLong keysRevoked = new AtomicLong();

  public MetricsSampler(
      MeterRegistry registry,
      JdbcTemplate jdbc,
      AmqpAdmin admin,
      Clock clock,
      EncryptionKeyUsage keyUsage) {
    this.keyUsage = keyUsage;
    this.encryptionSecrets = MultiGauge.builder("hookrelay.encryption.secrets").register(registry);
    this.jdbc = jdbc;
    this.admin = admin;
    this.clock = clock;
    Gauge.builder("hookrelay.deliveries.backlog", pending, AtomicLong::get)
        .tag("status", "pending")
        .register(registry);
    Gauge.builder("hookrelay.deliveries.backlog", failed, AtomicLong::get)
        .tag("status", "failed")
        .register(registry);
    Gauge.builder("hookrelay.deliveries.due", due, AtomicLong::get).register(registry);
    Gauge.builder("hookrelay.deliveries.oldest.due.age", oldestDueAgeSeconds, AtomicLong::get)
        .baseUnit("seconds")
        .register(registry);
    Gauge.builder("hookrelay.api_keys", keysActive, AtomicLong::get)
        .tag("state", "active")
        .register(registry);
    Gauge.builder("hookrelay.api_keys", keysExpired, AtomicLong::get)
        .tag("state", "expired")
        .register(registry);
    Gauge.builder("hookrelay.api_keys", keysRevoked, AtomicLong::get)
        .tag("state", "revoked")
        .register(registry);
    Gauge.builder("hookrelay.queue.messages", workQueue, AtomicLong::get)
        .tag("queue", "work")
        .register(registry);
    Gauge.builder("hookrelay.queue.messages", dlq, AtomicLong::get)
        .tag("queue", "dlq")
        .register(registry);
  }

  @Scheduled(fixedDelayString = "${hookrelay.observability.sample-interval:15s}")
  public void sample() {
    sampleDatabase();
    sampleEncryption();
    sampleApiKeys();
    sampleQueue(DispatchConfig.QUEUE, workQueue);
    sampleQueue(DispatchConfig.DLQ, dlq);
  }

  private void sampleDatabase() {
    try {
      Timestamp now = Timestamp.from(clock.instant());
      jdbc.query(
          """
          SELECT count(*) FILTER (WHERE status = 'PENDING') AS pending,
                 count(*) FILTER (WHERE status = 'FAILED') AS failed,
                 count(*) FILTER (WHERE status IN ('PENDING', 'FAILED') AND next_attempt_at <= ?
                                    AND (locked_until IS NULL OR locked_until < ?)) AS due,
                 min(next_attempt_at) FILTER (WHERE status IN ('PENDING', 'FAILED')
                                    AND next_attempt_at <= ?
                                    AND (locked_until IS NULL OR locked_until < ?)) AS oldest
            FROM deliveries
           WHERE status IN ('PENDING', 'FAILED')
          """,
          rs -> {
            pending.set(rs.getLong("pending"));
            failed.set(rs.getLong("failed"));
            due.set(rs.getLong("due"));
            Timestamp oldest = rs.getTimestamp("oldest");
            Instant at = oldest == null ? null : oldest.toInstant();
            oldestDueAgeSeconds.set(
                at == null ? 0 : Math.max(0, Duration.between(at, clock.instant()).toSeconds()));
          },
          now,
          now,
          now,
          now);
    } catch (RuntimeException e) {
      log.debug("Could not sample delivery gauges: {}", e.toString());
    }
  }

  private void sampleApiKeys() {
    try {
      Timestamp now = Timestamp.from(clock.instant());
      jdbc.query(
          """
          SELECT count(*) FILTER (WHERE revoked_at IS NULL
                                    AND (expires_at IS NULL OR expires_at > ?)) AS active,
                 count(*) FILTER (WHERE revoked_at IS NULL AND expires_at <= ?) AS expired,
                 count(*) FILTER (WHERE revoked_at IS NOT NULL) AS revoked
            FROM api_keys
          """,
          rs -> {
            keysActive.set(rs.getLong("active"));
            keysExpired.set(rs.getLong("expired"));
            keysRevoked.set(rs.getLong("revoked"));
          },
          now,
          now);
    } catch (RuntimeException e) {
      log.debug("Could not sample API key gauge: {}", e.toString());
    }
  }

  private void sampleEncryption() {
    try {
      encryptionSecrets.register(
          keyUsage.countByKeyId().entrySet().stream()
              .map(e -> MultiGauge.Row.of(Tags.of("key_id", e.getKey()), e.getValue()))
              .toList(),
          true);
    } catch (RuntimeException e) {
      log.debug("Could not sample encryption gauge: {}", e.toString());
    }
  }

  private void sampleQueue(String queue, AtomicLong target) {
    try {
      QueueInformation info = admin.getQueueInfo(queue);
      if (info != null) {
        target.set(info.getMessageCount());
      }
    } catch (RuntimeException e) {
      log.debug("Could not sample queue {}: {}", queue, e.toString());
    }
  }
}
