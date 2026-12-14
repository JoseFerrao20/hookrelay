package io.github.joseferrao20.hookrelay.observability;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.common.ConflictException;
import io.github.joseferrao20.hookrelay.common.SecretCipher;
import io.github.joseferrao20.hookrelay.delivery.Delivery;
import io.github.joseferrao20.hookrelay.delivery.DeliveryAttemptRepository;
import io.github.joseferrao20.hookrelay.delivery.DeliveryRepository;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.endpoint.EndpointRepository;
import io.github.joseferrao20.hookrelay.event.CreateEventRequest;
import io.github.joseferrao20.hookrelay.event.Event;
import io.github.joseferrao20.hookrelay.event.EventRepository;
import io.github.joseferrao20.hookrelay.event.EventService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** Counters and timers of the metrics catalogue, observed through the context's registry. */
@Import({
  TestcontainersConfiguration.class,
  io.github.joseferrao20.hookrelay.TestAuthConfiguration.class
})
@SpringBootTest(
    properties = {
      "hookrelay.dispatch.enabled=true",
      "hookrelay.dispatch.poll-interval=200ms",
      "hookrelay.dispatch.connect-timeout=1s",
      "hookrelay.dispatch.request-timeout=2s",
      "hookrelay.retry.max-attempts=2",
      "hookrelay.retry.initial-delay=200ms",
      "hookrelay.retry.max-delay=500ms",
      "hookrelay.retry.jitter=0",
      "hookrelay.security.ssrf.allow-private-networks=false",
      "hookrelay.security.ssrf.allowed-hosts=localhost",
    })
class MetricsIntegrationTest {

  @RegisterExtension
  static WireMockExtension wm =
      WireMockExtension.newInstance()
          .options(WireMockConfiguration.wireMockConfig().dynamicPort())
          .build();

  @Autowired MeterRegistry registry;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate jdbc;
  @Autowired EventService eventService;
  @Autowired DeliveryRepository deliveries;
  @Autowired DeliveryAttemptRepository attempts;
  @Autowired EventRepository events;
  @Autowired EndpointRepository endpoints;
  @Autowired SecretCipher cipher;

  @BeforeEach
  void clean() {
    jdbc.update("DELETE FROM delivery_attempts");
    jdbc.update("DELETE FROM deliveries");
    jdbc.update("DELETE FROM events");
    jdbc.update("DELETE FROM endpoints");
    wm.resetAll();
  }

  private double counter(String name, String... tags) {
    var c = registry.find(name).tags(tags).counter();
    return c == null ? 0 : c.count();
  }

  private long timerCount(String name, String... tags) {
    var t = registry.find(name).tags(tags).timer();
    return t == null ? 0 : t.count();
  }

  private Delivery deliveryTo(String url) throws Exception {
    Instant now = Instant.now();
    UUID id = UUID.randomUUID();
    Endpoint endpoint =
        endpoints.save(
            new Endpoint(id, url, null, cipher.encrypt(id, "whsec_x"), true, Set.of("*"), now));
    Event event = events.save(new Event("a.b", json.readTree("{\"x\":1}"), null, now));
    return deliveries.save(new Delivery(event.getId(), endpoint.getId(), now.minusSeconds(1)));
  }

  private void awaitStatus(Delivery d, String status) {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () ->
                assertThat(
                        jdbc.queryForObject(
                            "SELECT status FROM deliveries WHERE id = ?", String.class, d.getId()))
                    .isEqualTo(status));
  }

  /** The metrics are recorded just after the row is committed, so wait for them. */
  private void awaitCounter(double expected, String name, String... tags) {
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(counter(name, tags)).isEqualTo(expected));
  }

  @Test
  void successRecordsAttemptCompletedAndLatency() throws Exception {
    wm.stubFor(post(urlEqualTo("/ok")).willReturn(aResponse().withStatus(200)));
    double attemptsBefore =
        counter("hookrelay.delivery.attempts", "outcome", "succeeded", "status_class", "2xx");
    double doneBefore =
        counter("hookrelay.deliveries.completed", "status", "succeeded", "reason", "delivered");
    long latencyBefore = timerCount("hookrelay.delivery.latency");
    long durationBefore = timerCount("hookrelay.delivery.attempt.duration", "outcome", "succeeded");

    Delivery d = deliveryTo("http://localhost:" + wm.getPort() + "/ok");
    awaitStatus(d, "SUCCEEDED");

    awaitCounter(
        attemptsBefore + 1,
        "hookrelay.delivery.attempts",
        "outcome",
        "succeeded",
        "status_class",
        "2xx");
    awaitCounter(
        doneBefore + 1,
        "hookrelay.deliveries.completed",
        "status",
        "succeeded",
        "reason",
        "delivered");
    assertThat(timerCount("hookrelay.delivery.latency")).isEqualTo(latencyBefore + 1);
    assertThat(timerCount("hookrelay.delivery.attempt.duration", "outcome", "succeeded"))
        .isEqualTo(durationBefore + 1);
  }

  @Test
  void repeated500EndsDeadAsExhausted() throws Exception {
    wm.stubFor(post(urlEqualTo("/down")).willReturn(aResponse().withStatus(500)));
    double failedBefore =
        counter("hookrelay.delivery.attempts", "outcome", "failed", "status_class", "5xx");
    double deadBefore =
        counter("hookrelay.deliveries.completed", "status", "dead", "reason", "exhausted");

    Delivery d = deliveryTo("http://localhost:" + wm.getPort() + "/down");
    awaitStatus(d, "DEAD");

    awaitCounter(
        deadBefore + 1, "hookrelay.deliveries.completed", "status", "dead", "reason", "exhausted");
    assertThat(counter("hookrelay.delivery.attempts", "outcome", "failed", "status_class", "5xx"))
        .isEqualTo(failedBefore + 2);
  }

  @Test
  void goneEndsDeadAsGone() throws Exception {
    wm.stubFor(post(urlEqualTo("/gone")).willReturn(aResponse().withStatus(410)));
    double before = counter("hookrelay.deliveries.completed", "status", "dead", "reason", "gone");
    double attemptsBefore =
        counter("hookrelay.delivery.attempts", "outcome", "failed", "status_class", "4xx");

    Delivery d = deliveryTo("http://localhost:" + wm.getPort() + "/gone");
    awaitStatus(d, "DEAD");

    awaitCounter(before + 1, "hookrelay.deliveries.completed", "status", "dead", "reason", "gone");
    assertThat(counter("hookrelay.delivery.attempts", "outcome", "failed", "status_class", "4xx"))
        .isEqualTo(attemptsBefore + 1);
  }

  @Test
  void ssrfBlockedIsDeadAsBlocked() throws Exception {
    double before =
        counter("hookrelay.deliveries.completed", "status", "dead", "reason", "blocked");
    double attemptsBefore =
        counter("hookrelay.delivery.attempts", "outcome", "blocked", "status_class", "none");

    Delivery d = deliveryTo("http://127.0.0.1:" + wm.getPort() + "/x");
    awaitStatus(d, "DEAD");

    awaitCounter(
        before + 1, "hookrelay.deliveries.completed", "status", "dead", "reason", "blocked");
    assertThat(counter("hookrelay.delivery.attempts", "outcome", "blocked", "status_class", "none"))
        .isEqualTo(attemptsBefore + 1);
  }

  @Test
  void deletedEndpointIsSkipped() throws Exception {
    double before =
        counter("hookrelay.deliveries.completed", "status", "dead", "reason", "endpoint_deleted");
    double skippedBefore =
        counter("hookrelay.delivery.attempts", "outcome", "skipped", "status_class", "none");
    Delivery d = deliveryTo("http://localhost:" + wm.getPort() + "/x");
    jdbc.update(
        "UPDATE deliveries SET next_attempt_at = now() + interval '1 hour' WHERE id = ?",
        d.getId());
    jdbc.update("UPDATE endpoints SET deleted_at = now() WHERE id = ?", d.getEndpointId());
    jdbc.update(
        "UPDATE deliveries SET next_attempt_at = now() - interval '1 second' WHERE id = ?",
        d.getId());

    awaitStatus(d, "DEAD");

    awaitCounter(
        before + 1,
        "hookrelay.deliveries.completed",
        "status",
        "dead",
        "reason",
        "endpoint_deleted");
    assertThat(counter("hookrelay.delivery.attempts", "outcome", "skipped", "status_class", "none"))
        .isEqualTo(skippedBefore + 1);
    assertThat(wm.getAllServeEvents()).isEmpty();
  }

  @Test
  void eventIngestionCountsCreatedReplayedAndConflict() throws Exception {
    wm.stubFor(post(urlEqualTo("/ev")).willReturn(aResponse().withStatus(200)));
    Instant now = Instant.now();
    UUID id = UUID.randomUUID();
    endpoints.save(
        new Endpoint(
            id,
            "http://localhost:" + wm.getPort() + "/ev",
            null,
            cipher.encrypt(id, "whsec_x"),
            true,
            Set.of("*"),
            now));
    double created = counter("hookrelay.events.ingested", "result", "created");
    double replayed = counter("hookrelay.events.ingested", "result", "replayed");
    double conflict = counter("hookrelay.events.ingested", "result", "conflict");
    double deliveriesCreated = counter("hookrelay.deliveries.created");
    String key = "metrics-" + UUID.randomUUID();
    CreateEventRequest request = new CreateEventRequest("a.b", json.readTree("{\"x\":1}"));
    CreateEventRequest other = new CreateEventRequest("a.b", json.readTree("{\"x\":2}"));

    eventService.create(key, request);
    eventService.create(key, request);
    assertThatThrownBy(() -> eventService.create(key, other)).isInstanceOf(ConflictException.class);

    assertThat(counter("hookrelay.events.ingested", "result", "created")).isEqualTo(created + 1);
    assertThat(counter("hookrelay.events.ingested", "result", "replayed")).isEqualTo(replayed + 1);
    assertThat(counter("hookrelay.events.ingested", "result", "conflict")).isEqualTo(conflict + 1);
    assertThat(counter("hookrelay.deliveries.created")).isEqualTo(deliveriesCreated + 1);
    await().atMost(Duration.ofSeconds(20)).until(() -> !wm.getAllServeEvents().isEmpty());
  }
}
