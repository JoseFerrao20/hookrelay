package io.github.joseferrao20.hookrelay.retention;

import io.github.joseferrao20.hookrelay.observability.HookrelayMetrics;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes old finished events (with their deliveries and attempts), purgeable soft-deleted
 * endpoints and old audit rows, in batches. Every batch transaction first takes a transaction-level
 * advisory lock, so only one instance cleans at a time; an instance that does not get the lock
 * skips the run.
 */
@Component
@EnableConfigurationProperties(RetentionProperties.class)
@ConditionalOnProperty(
    name = "hookrelay.retention.enabled",
    havingValue = "true",
    matchIfMissing = true)
public class RetentionJob {

  static final long ADVISORY_LOCK_KEY = 7316001L;
  private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);

  /** Deleted row counts of one run. */
  public record Result(long events, long deliveries, long attempts, long endpoints, long audit) {}

  /** Outcome of one batch: {@code null} when the advisory lock was not obtained. */
  private record Batch(long events, long deliveries, long attempts, long endpoints, long audit) {
    long size() {
      return events + endpoints + audit;
    }
  }

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final RetentionProperties props;
  private final Clock clock;
  private final HookrelayMetrics metrics;

  public RetentionJob(
      JdbcTemplate jdbc,
      TransactionTemplate tx,
      RetentionProperties props,
      Clock clock,
      HookrelayMetrics metrics) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.props = props;
    this.clock = clock;
    this.metrics = metrics;
  }

  @Scheduled(
      initialDelayString = "${hookrelay.retention.interval:1h}",
      fixedDelayString = "${hookrelay.retention.interval:1h}")
  public void scheduledRun() {
    try {
      run();
    } catch (RuntimeException e) {
      log.warn("Retention run failed, will retry on the next tick: {}", e.toString());
    }
  }

  /** Runs one retention pass and returns what it deleted (all zero when skipped). */
  public Result run() {
    Instant now = clock.instant();
    Timestamp eventsCutoff = Timestamp.from(now.minus(props.events()));
    Timestamp auditCutoff = Timestamp.from(now.minus(props.audit()));
    long events = 0;
    long deliveries = 0;
    long attempts = 0;
    long endpoints = 0;
    long audit = 0;
    boolean skipped = false;
    for (int i = 0; i < props.maxBatchesPerRun(); i++) {
      Batch b = tx.execute(status -> batch(eventsCutoff, auditCutoff));
      if (b == null) {
        skipped = true;
        break;
      }
      events += b.events();
      deliveries += b.deliveries();
      attempts += b.attempts();
      endpoints += b.endpoints();
      audit += b.audit();
      if (b.size() == 0) {
        break;
      }
    }
    metrics.retentionDeleted("events", events);
    metrics.retentionDeleted("deliveries", deliveries);
    metrics.retentionDeleted("attempts", attempts);
    metrics.retentionDeleted("endpoints", endpoints);
    metrics.retentionDeleted("audit", audit);
    if (skipped && events + endpoints + audit == 0) {
      log.info("Retention run skipped: another instance holds the advisory lock");
    } else {
      log.info(
          "Retention run deleted events={} deliveries={} attempts={} endpoints={} audit={}",
          events,
          deliveries,
          attempts,
          endpoints,
          audit);
    }
    return new Result(events, deliveries, attempts, endpoints, audit);
  }

  /** One batch in one transaction; {@code null} when another instance holds the lock. */
  private Batch batch(Timestamp eventsCutoff, Timestamp auditCutoff) {
    Boolean locked =
        jdbc.queryForObject(
            "SELECT pg_try_advisory_xact_lock(?)", Boolean.class, ADVISORY_LOCK_KEY);
    if (!Boolean.TRUE.equals(locked)) {
      return null;
    }
    int limit = props.batchSize();
    List<java.util.UUID> eventIds =
        jdbc.queryForList(
            """
            SELECT e.id FROM events e
             WHERE e.created_at < ?
               AND NOT EXISTS (SELECT 1 FROM deliveries d
                                WHERE d.event_id = e.id AND d.status IN ('PENDING', 'FAILED'))
             ORDER BY e.created_at
             LIMIT ?
            """,
            java.util.UUID.class,
            eventsCutoff,
            limit);
    long attempts = 0;
    long deliveries = 0;
    long events = 0;
    if (!eventIds.isEmpty()) {
      java.util.UUID[] ids = eventIds.toArray(new java.util.UUID[0]);
      attempts =
          jdbc.update(
              "DELETE FROM delivery_attempts WHERE delivery_id IN"
                  + " (SELECT id FROM deliveries WHERE event_id = ANY (?))",
              (Object) ids);
      deliveries = jdbc.update("DELETE FROM deliveries WHERE event_id = ANY (?)", (Object) ids);
      events = jdbc.update("DELETE FROM events WHERE id = ANY (?)", (Object) ids);
    }
    long endpoints =
        jdbc.update(
            """
            DELETE FROM endpoints WHERE id IN (
                SELECT e.id FROM endpoints e
                 WHERE e.deleted_at IS NOT NULL AND e.deleted_at < ?
                   AND NOT EXISTS (SELECT 1 FROM deliveries d WHERE d.endpoint_id = e.id)
                 LIMIT ?)
            """,
            eventsCutoff,
            limit);
    long audit =
        jdbc.update(
            "DELETE FROM audit_log WHERE id IN"
                + " (SELECT id FROM audit_log WHERE occurred_at < ? LIMIT ?)",
            auditCutoff,
            limit);
    return new Batch(events, deliveries, attempts, endpoints, audit);
  }
}
