package io.github.joseferrao20.hookrelay.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Counters and timers of the metrics catalogue (E5 contract section 3). Every tag has a fixed,
 * small set of values; ids, URLs, hosts and error messages are never used as tag values.
 */
@Component
public class HookrelayMetrics {

  public static final String OUTCOME_SUCCEEDED = "succeeded";
  public static final String OUTCOME_FAILED = "failed";
  public static final String OUTCOME_BLOCKED = "blocked";
  public static final String OUTCOME_SKIPPED = "skipped";

  public static final String REASON_DELIVERED = "delivered";
  public static final String REASON_EXHAUSTED = "exhausted";
  public static final String REASON_GONE = "gone";
  public static final String REASON_ENDPOINT_DISABLED = "endpoint_disabled";
  public static final String REASON_ENDPOINT_DELETED = "endpoint_deleted";
  public static final String REASON_BLOCKED = "blocked";

  private static final List<String> OUTCOMES =
      List.of(OUTCOME_SUCCEEDED, OUTCOME_FAILED, OUTCOME_BLOCKED, OUTCOME_SKIPPED);
  private static final List<String> DEAD_REASONS =
      List.of(
          REASON_EXHAUSTED,
          REASON_GONE,
          REASON_ENDPOINT_DISABLED,
          REASON_ENDPOINT_DELETED,
          REASON_BLOCKED);

  private static final List<String> ADMIN_ACTIONS =
      List.of(
          "endpoint.create",
          "endpoint.update",
          "endpoint.delete",
          "endpoint.secret_rotate",
          "delivery.retry",
          "delivery.bulk_retry",
          "event.replay",
          "endpoint.recover",
          "dlq.redrive",
          "dlq.purge",
          "encryption.reencrypt",
          "api_key.create",
          "api_key.revoke");

  private final MeterRegistry registry;
  private final Timer latency;
  private final Counter deliveriesCreated;
  private final Counter pollerPublished;
  private final Counter pollerFailures;
  private final Counter payloadTooLarge;

  public HookrelayMetrics(MeterRegistry registry) {
    this.registry = registry;
    for (String result : List.of("created", "replayed", "conflict")) {
      ingested(result);
    }
    for (String outcome : OUTCOMES) {
      durationTimer(outcome);
    }
    attemptCounter(OUTCOME_SUCCEEDED, "2xx");
    for (String cls : List.of("3xx", "4xx", "5xx", "none")) {
      attemptCounter(OUTCOME_FAILED, cls);
    }
    attemptCounter(OUTCOME_BLOCKED, "none");
    attemptCounter(OUTCOME_SKIPPED, "none");
    completedCounter("succeeded", REASON_DELIVERED);
    for (String reason : DEAD_REASONS) {
      completedCounter("dead", reason);
    }
    for (String action : ADMIN_ACTIONS) {
      adminCounter(action);
    }
    this.latency =
        Timer.builder("hookrelay.delivery.latency")
            .description("Time from delivery creation to success")
            .serviceLevelObjectives(
                Duration.ofSeconds(1),
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                Duration.ofMinutes(1),
                Duration.ofMinutes(5),
                Duration.ofMinutes(15),
                Duration.ofHours(1),
                Duration.ofHours(4))
            .register(registry);
    this.deliveriesCreated = Counter.builder("hookrelay.fanout.deliveries").register(registry);
    this.pollerPublished = Counter.builder("hookrelay.poller.published").register(registry);
    this.pollerFailures = Counter.builder("hookrelay.poller.failures").register(registry);
    this.payloadTooLarge = Counter.builder("hookrelay.api.payload_too_large").register(registry);
    for (String type : RETENTION_TYPES) {
      retentionCounter(type);
    }
  }

  public static final List<String> RETENTION_TYPES =
      List.of("events", "deliveries", "attempts", "endpoints", "audit");

  public void payloadTooLarge() {
    payloadTooLarge.increment();
  }

  /**
   * The key name comes from configuration or from the {@code api_keys} table, so the tag has one
   * value per key ever created, revoked keys included.
   */
  public void apiRateLimited(String keyName) {
    Counter.builder("hookrelay.api.rate_limited")
        .tag("key", keyName)
        .register(registry)
        .increment();
  }

  /** {@code type} is one of {@link #RETENTION_TYPES}. */
  public void retentionDeleted(String type, long count) {
    if (count > 0) {
      retentionCounter(type).increment(count);
    }
  }

  private Counter retentionCounter(String type) {
    return Counter.builder("hookrelay.retention.deleted").tag("type", type).register(registry);
  }

  /** {@code result} is one of created, replayed, conflict. */
  public void eventIngested(String result) {
    ingested(result).increment();
  }

  public void deliveriesCreated(int count) {
    deliveriesCreated.increment(count);
  }

  /** Records one attempt; {@code statusCode} is null when there was no HTTP response. */
  public void attempt(String outcome, Integer statusCode, long durationMs) {
    attemptCounter(outcome, statusClass(statusCode)).increment();
    durationTimer(outcome).record(Duration.ofMillis(durationMs));
  }

  /** Call only when the record update was applied. */
  public void completed(String status, String reason) {
    completedCounter(status, reason).increment();
  }

  /** {@code action} is one of the audited action names. */
  public void adminOperation(String action) {
    adminCounter(action).increment();
  }

  private Counter adminCounter(String action) {
    return Counter.builder("hookrelay.admin.operations").tag("action", action).register(registry);
  }

  public void latency(Duration d) {
    latency.record(d.isNegative() ? Duration.ZERO : d);
  }

  public void pollerPublished(int count) {
    pollerPublished.increment(count);
  }

  public void pollerFailure() {
    pollerFailures.increment();
  }

  public static String statusClass(Integer statusCode) {
    if (statusCode == null) {
      return "none";
    }
    int c = statusCode / 100;
    return c >= 2 && c <= 5 ? c + "xx" : "none";
  }

  private Counter ingested(String result) {
    return Counter.builder("hookrelay.events.ingested").tag("result", result).register(registry);
  }

  private Counter attemptCounter(String outcome, String statusClass) {
    return Counter.builder("hookrelay.delivery.attempts")
        .tag("outcome", outcome)
        .tag("status_class", statusClass)
        .register(registry);
  }

  private Timer durationTimer(String outcome) {
    return Timer.builder("hookrelay.delivery.attempt.duration")
        .tag("outcome", outcome)
        .serviceLevelObjectives(
            Duration.ofMillis(50),
            Duration.ofMillis(100),
            Duration.ofMillis(250),
            Duration.ofMillis(500),
            Duration.ofSeconds(1),
            Duration.ofMillis(2500),
            Duration.ofSeconds(5),
            Duration.ofSeconds(10))
        .register(registry);
  }

  private Counter completedCounter(String status, String reason) {
    return Counter.builder("hookrelay.deliveries.completed")
        .tag("status", status)
        .tag("reason", reason)
        .register(registry);
  }
}
