package io.github.joseferrao20.hookrelay.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.common.SecretCipher;
import io.github.joseferrao20.hookrelay.delivery.Delivery;
import io.github.joseferrao20.hookrelay.delivery.DeliveryAttemptRepository;
import io.github.joseferrao20.hookrelay.delivery.DeliveryRepository;
import io.github.joseferrao20.hookrelay.dispatch.DispatchConfig;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.endpoint.EndpointRepository;
import io.github.joseferrao20.hookrelay.event.Event;
import io.github.joseferrao20.hookrelay.event.EventRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "hookrelay.dispatch.enabled=false",
      "hookrelay.observability.sample-interval=1h",
    })
class MetricsSamplerTest {

  @Autowired MetricsSampler sampler;
  @Autowired MeterRegistry registry;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper json;
  @Autowired AmqpAdmin admin;
  @Autowired RabbitTemplate rabbit;
  @Autowired DeliveryRepository deliveries;
  @Autowired DeliveryAttemptRepository attempts;
  @Autowired EventRepository events;
  @Autowired EndpointRepository endpoints;
  @Autowired SecretCipher cipher;

  @BeforeEach
  void clean() {
    attempts.deleteAll();
    deliveries.deleteAll();
    events.deleteAll();
    endpoints.deleteAll();
  }

  private double gauge(String name, String... tags) {
    return registry.get(name).tags(tags).gauge().value();
  }

  private UUID delivery(String status, String nextAttemptSql, String lockedSql) throws Exception {
    Instant now = Instant.now();
    UUID endpointId = UUID.randomUUID();
    endpoints.save(
        new Endpoint(
            endpointId,
            "http://localhost:1/x",
            null,
            cipher.encrypt(endpointId, "whsec_x"),
            true,
            Set.of("*"),
            now));
    Event event = events.save(new Event("a.b", json.readTree("{}"), null, now));
    Delivery d = deliveries.save(new Delivery(event.getId(), endpointId, now));
    jdbc.update(
        "UPDATE deliveries SET status = ?, next_attempt_at = "
            + nextAttemptSql
            + ", locked_until = "
            + lockedSql
            + " WHERE id = ?",
        status,
        d.getId());
    return d.getId();
  }

  @Test
  void gaugesReflectKnownRows() throws Exception {
    // pending, due 100 s ago: due, the oldest
    delivery("PENDING", "now() - interval '100 seconds'", "NULL");
    // pending in the future: backlog only
    delivery("PENDING", "now() + interval '1 hour'", "NULL");
    // failed, due 10 s ago: due
    delivery("FAILED", "now() - interval '10 seconds'", "NULL");
    // failed, due but leased: backlog only
    delivery("FAILED", "now() - interval '500 seconds'", "now() + interval '1 hour'");
    // failed with an expired lease: due
    delivery("FAILED", "now() - interval '20 seconds'", "now() - interval '1 minute'");
    // terminal rows never count
    delivery("SUCCEEDED", "NULL", "NULL");
    delivery("DEAD", "NULL", "NULL");

    sampler.sample();

    assertThat(gauge("hookrelay.deliveries.backlog", "status", "pending")).isEqualTo(2);
    assertThat(gauge("hookrelay.deliveries.backlog", "status", "failed")).isEqualTo(3);
    assertThat(gauge("hookrelay.deliveries.due")).isEqualTo(3);
    assertThat(gauge("hookrelay.deliveries.oldest.due.age")).isBetween(99.0, 130.0);
  }

  @Test
  void emptyTableGivesZeroes() {
    sampler.sample();

    assertThat(gauge("hookrelay.deliveries.backlog", "status", "pending")).isZero();
    assertThat(gauge("hookrelay.deliveries.due")).isZero();
    assertThat(gauge("hookrelay.deliveries.oldest.due.age")).isZero();
  }

  @Test
  void queueGaugesSeeTheDeadLetterQueue() {
    admin.purgeQueue(DispatchConfig.DLQ, true);
    admin.purgeQueue(DispatchConfig.QUEUE, true);
    sampler.sample();
    assertThat(gauge("hookrelay.queue.messages", "queue", "dlq")).isZero();

    rabbit.convertAndSend(DispatchConfig.DLX, DispatchConfig.DEAD_ROUTING_KEY, "{\"x\":1}");
    rabbit.convertAndSend(DispatchConfig.DLX, DispatchConfig.DEAD_ROUTING_KEY, "{\"x\":2}");

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              sampler.sample();
              assertThat(gauge("hookrelay.queue.messages", "queue", "dlq")).isEqualTo(2);
            });
    assertThat(gauge("hookrelay.queue.messages", "queue", "work")).isZero();
    admin.purgeQueue(DispatchConfig.DLQ, true);
  }
}
