package io.github.joseferrao20.hookrelay.observability;

import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.API_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

/** Default configuration: tracing is off, the Prometheus endpoint needs the key. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "hookrelay.dispatch.enabled=false",
      // @SpringBootTest turns metric export off by default
      "management.prometheus.metrics.export.enabled=true",
    })
class ActuatorAndRequestIdTest {

  @Autowired TestRestTemplate rest;
  @Autowired ApplicationContext context;

  private ResponseEntity<String> get(String path, String requestId, boolean withKey) {
    HttpHeaders headers = new HttpHeaders();
    if (withKey) {
      headers.setBearerAuth(API_KEY);
    }
    if (requestId != null) {
      headers.set("X-Request-Id", requestId);
    }
    return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
  }

  @Test
  void prometheusRequiresTheKey() {
    assertThat(get("/actuator/prometheus", null, false).getStatusCode().value()).isEqualTo(401);
  }

  @Test
  void prometheusWithKeyExposesTheCatalogue() {
    ResponseEntity<String> r = get("/actuator/prometheus", null, true);
    assertThat(r.getStatusCode().value()).isEqualTo(200);
    assertThat(r.getBody())
        .contains("hookrelay_delivery_attempts_total")
        .contains("application=\"hookrelay\"")
        .contains("hookrelay_events_ingested_total")
        // the Prometheus client library strips the reserved "_created" suffix of counter names, so
        // hookrelay.deliveries.created is exposed as hookrelay_deliveries_total
        .contains("hookrelay_deliveries_total")
        .contains("hookrelay_delivery_attempt_duration_seconds_bucket")
        .contains("hookrelay_deliveries_completed_total")
        .contains("hookrelay_delivery_latency_seconds_bucket")
        .contains("hookrelay_deliveries_backlog")
        .contains("hookrelay_deliveries_due")
        .contains("hookrelay_deliveries_oldest_due_age_seconds")
        .contains("hookrelay_queue_messages")
        .contains("hookrelay_poller_published_total")
        .contains("hookrelay_poller_failures_total");
  }

  @Test
  void healthStaysPublic() {
    assertThat(get("/actuator/health", null, false).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void validRequestIdIsEchoed() {
    ResponseEntity<String> r = get("/actuator/health", "smoke-abc.123_X", false);
    assertThat(r.getHeaders().getFirst("X-Request-Id")).isEqualTo("smoke-abc.123_X");
  }

  @Test
  void invalidRequestIdIsReplacedByUuid() {
    for (String bad : new String[] {"x".repeat(65), "bad id!", "a/b", "é"}) {
      String echoed = get("/actuator/health", bad, false).getHeaders().getFirst("X-Request-Id");
      assertThat(echoed).isNotEqualTo(bad);
      assertThat(UUID.fromString(echoed)).isNotNull();
    }
  }

  @Test
  void missingRequestIdIsGenerated() {
    String echoed = get("/actuator/health", null, false).getHeaders().getFirst("X-Request-Id");
    assertThat(UUID.fromString(echoed)).isNotNull();
  }

  @Test
  void unauthorizedResponseCarriesTheRequestId() {
    ResponseEntity<String> r = get("/api/v1/endpoints", "req-401", false);
    assertThat(r.getStatusCode().value()).isEqualTo(401);
    assertThat(r.getHeaders().getFirst("X-Request-Id")).isEqualTo("req-401");
  }

  @Test
  void tracingIsOffByDefault() {
    assertThat(context.getBeanNamesForType(io.opentelemetry.sdk.trace.export.SpanExporter.class))
        .isEmpty();
  }
}
