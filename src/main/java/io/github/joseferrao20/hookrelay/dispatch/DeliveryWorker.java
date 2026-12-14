package io.github.joseferrao20.hookrelay.dispatch;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.joseferrao20.hookrelay.common.SecretCipher;
import io.github.joseferrao20.hookrelay.delivery.Delivery;
import io.github.joseferrao20.hookrelay.delivery.DeliveryAttempt;
import io.github.joseferrao20.hookrelay.delivery.DeliveryAttemptRepository;
import io.github.joseferrao20.hookrelay.delivery.DeliveryRepository;
import io.github.joseferrao20.hookrelay.delivery.DeliveryStatus;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.endpoint.EndpointRepository;
import io.github.joseferrao20.hookrelay.event.Event;
import io.github.joseferrao20.hookrelay.event.EventRepository;
import io.github.joseferrao20.hookrelay.observability.HookrelayMetrics;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Consumes dispatch messages: claim by version, send over HTTP, record the outcome. */
@Component
public class DeliveryWorker {

  private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

  private final DeliveryRepository deliveries;
  private final DeliveryAttemptRepository attempts;
  private final EventRepository events;
  private final EndpointRepository endpoints;
  private final WebhookSender sender;
  private final DispatchProperties props;
  private final RetryPolicy retryPolicy;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final SecretCipher cipher;
  private final HookrelayMetrics metrics;
  private final ObservationRegistry observations;

  public DeliveryWorker(
      DeliveryRepository deliveries,
      DeliveryAttemptRepository attempts,
      EventRepository events,
      EndpointRepository endpoints,
      WebhookSender sender,
      DispatchProperties props,
      RetryPolicy retryPolicy,
      Clock clock,
      TransactionTemplate tx,
      SecretCipher cipher,
      HookrelayMetrics metrics,
      ObservationRegistry observations) {
    this.deliveries = deliveries;
    this.attempts = attempts;
    this.events = events;
    this.endpoints = endpoints;
    this.sender = sender;
    this.props = props;
    this.retryPolicy = retryPolicy;
    this.clock = clock;
    this.tx = tx;
    this.cipher = cipher;
    this.metrics = metrics;
    this.observations = observations;
  }

  /** Everything needed to send, loaded in the claim transaction. */
  private record Claim(
      int attemptNumber,
      int attemptOffset,
      UUID replayOf,
      long version,
      UUID eventId,
      UUID endpointId,
      Instant createdAt,
      String eventType,
      JsonNode payload,
      String url,
      List<String> signingSecrets,
      String blockedReason) {}

  private static final String ENDPOINT_DELETED = "Endpoint deleted";
  private static final String ENDPOINT_DISABLED = "Endpoint disabled";

  @RabbitListener(
      queues = DispatchConfig.QUEUE,
      concurrency = "${hookrelay.dispatch.consumers:16}",
      autoStartup = "${hookrelay.dispatch.enabled:true}")
  public void onMessage(DeliveryMessage message) {
    MDC.put("deliveryId", message.deliveryId().toString());
    try {
      process(message);
    } finally {
      MDC.remove("deliveryId");
      MDC.remove("eventId");
      MDC.remove("endpointId");
      MDC.remove("attempt");
    }
  }

  private void process(DeliveryMessage message) {
    Claim claim = tx.execute(status -> claim(message));
    if (claim == null) {
      log.debug(
          "Stale or duplicate message for delivery {} version {}",
          message.deliveryId(),
          message.version());
      return;
    }
    MDC.put("eventId", claim.eventId().toString());
    MDC.put("endpointId", claim.endpointId().toString());
    MDC.put("attempt", Integer.toString(claim.attemptNumber()));

    Instant startedAt = clock.instant();
    SendResult result;
    if (claim.blockedReason() != null) {
      result = new SendResult(null, claim.blockedReason(), 0);
    } else {
      result = observedSend(message, claim);
    }
    record(message.deliveryId(), claim, startedAt, result);
  }

  /** Wraps the HTTP send in the {@code hookrelay.webhook.send} observation (span + timer). */
  private SendResult observedSend(DeliveryMessage message, Claim claim) {
    Observation observation =
        Observation.createNotStarted("hookrelay.webhook.send", observations)
            .highCardinalityKeyValue("delivery.id", message.deliveryId().toString())
            .highCardinalityKeyValue("endpoint.host", hostOf(claim.url()))
            .start();
    try (Observation.Scope ignored = observation.openScope()) {
      SendResult result =
          sender.send(
              message.deliveryId(),
              claim.replayOf(),
              claim.eventId(),
              claim.eventType(),
              claim.attemptNumber(),
              claim.url(),
              claim.payload(),
              claim.signingSecrets());
      observation.lowCardinalityKeyValue("outcome", outcomeOf(claim, result));
      observation.lowCardinalityKeyValue(
          "status_class", HookrelayMetrics.statusClass(result.responseStatus()));
      return result;
    } catch (RuntimeException e) {
      observation.error(e);
      throw e;
    } finally {
      observation.stop();
    }
  }

  private static String hostOf(String url) {
    try {
      String host = URI.create(url).getHost();
      return host != null ? host : "unknown";
    } catch (RuntimeException e) {
      return "unknown";
    }
  }

  private static String outcomeOf(Claim claim, SendResult result) {
    if (claim.blockedReason() != null) {
      return HookrelayMetrics.OUTCOME_SKIPPED;
    }
    if (result.blockedReason() != null) {
      return HookrelayMetrics.OUTCOME_BLOCKED;
    }
    return result.succeeded()
        ? HookrelayMetrics.OUTCOME_SUCCEEDED
        : HookrelayMetrics.OUTCOME_FAILED;
  }

  private Claim claim(DeliveryMessage message) {
    Instant now = clock.instant();
    List<Object[]> rows =
        deliveries.claim(message.deliveryId(), message.version(), now, now.plus(props.lease()));
    if (rows.isEmpty()) {
      return null;
    }
    int attemptNumber = ((Number) rows.get(0)[0]).intValue();
    long version = ((Number) rows.get(0)[1]).longValue();
    Delivery delivery = deliveries.findById(message.deliveryId()).orElseThrow();
    Event event = events.findById(delivery.getEventId()).orElseThrow();
    Endpoint endpoint = endpoints.findById(delivery.getEndpointId()).orElseThrow();
    String blocked = null;
    if (endpoint.getDeletedAt() != null) {
      blocked = ENDPOINT_DELETED;
    } else if (!endpoint.isEnabled()) {
      blocked = ENDPOINT_DISABLED;
    }
    List<String> secrets = blocked == null ? signingSecrets(endpoint, now) : List.of();
    return new Claim(
        attemptNumber,
        delivery.getAttemptOffset(),
        delivery.getReplayOf(),
        version,
        event.getId(),
        endpoint.getId(),
        delivery.getCreatedAt(),
        event.getEventType(),
        event.getPayload(),
        endpoint.getUrl(),
        secrets,
        blocked);
  }

  /** Current secret first, then the previous one while its grace period lasts (plaintext). */
  private List<String> signingSecrets(Endpoint endpoint, Instant now) {
    List<String> secrets = new ArrayList<>(2);
    secrets.add(cipher.decrypt(endpoint.getId(), endpoint.getSecret()));
    if (endpoint.getPreviousSecret() != null
        && endpoint.getPreviousSecretExpiresAt() != null
        && endpoint.getPreviousSecretExpiresAt().isAfter(now)) {
      secrets.add(cipher.decrypt(endpoint.getId(), endpoint.getPreviousSecret()));
    }
    return secrets;
  }

  private void record(UUID deliveryId, Claim claim, Instant startedAt, SendResult result) {
    DeliveryStatus outcome = result.succeeded() ? DeliveryStatus.SUCCEEDED : DeliveryStatus.FAILED;
    String blockedReason =
        claim.blockedReason() != null ? claim.blockedReason() : result.blockedReason();
    RetryDecision decision =
        blockedReason != null
            ? RetryPolicy.dead(blockedReason)
            : retryPolicy.decide(
                claim.attemptNumber(), claim.attemptOffset(), result, clock.instant());
    Integer updated =
        tx.execute(
            s -> {
              attempts.save(
                  new DeliveryAttempt(
                      deliveryId,
                      claim.attemptNumber(),
                      outcome,
                      startedAt,
                      result.durationMs(),
                      result.responseStatus(),
                      result.error()));
              return deliveries.recordResult(
                  deliveryId,
                  claim.version(),
                  decision.status().name(),
                  startedAt,
                  result.responseStatus(),
                  decision.lastError(),
                  decision.nextAttemptAt(),
                  clock.instant());
            });

    String attemptOutcome = outcomeOf(claim, result);
    metrics.attempt(attemptOutcome, result.responseStatus(), result.durationMs());
    log.atInfo()
        .addKeyValue("outcome", attemptOutcome)
        .addKeyValue("statusClass", HookrelayMetrics.statusClass(result.responseStatus()))
        .addKeyValue("durationMs", result.durationMs())
        .log("Delivery attempt finished");

    if (updated == null || updated == 0) {
      log.warn(
          "Lease for delivery {} expired before the result was recorded; attempt kept", deliveryId);
      return;
    }
    if (decision.status() == DeliveryStatus.SUCCEEDED) {
      metrics.completed("succeeded", HookrelayMetrics.REASON_DELIVERED);
      metrics.latency(Duration.between(claim.createdAt(), clock.instant()));
    } else if (decision.status() == DeliveryStatus.DEAD) {
      String reason = deadReason(claim, result);
      metrics.completed("dead", reason);
      log.atWarn().addKeyValue("reason", reason).log("Delivery dead");
    }
  }

  private static String deadReason(Claim claim, SendResult result) {
    if (ENDPOINT_DELETED.equals(claim.blockedReason())) {
      return HookrelayMetrics.REASON_ENDPOINT_DELETED;
    }
    if (claim.blockedReason() != null) {
      return HookrelayMetrics.REASON_ENDPOINT_DISABLED;
    }
    if (result.blockedReason() != null) {
      return HookrelayMetrics.REASON_BLOCKED;
    }
    if (result.responseStatus() != null && result.responseStatus() == 410) {
      return HookrelayMetrics.REASON_GONE;
    }
    return HookrelayMetrics.REASON_EXHAUSTED;
  }
}
