package io.github.joseferrao20.hookrelay.limits;

import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.ADMIN_API_KEY;
import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.API_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

@Import({TestcontainersConfiguration.class, RateLimitIntegrationTest.ClockConfig.class})
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "hookrelay.dispatch.enabled=false",
      "hookrelay.retention.enabled=false",
      "hookrelay.limits.api.rate=1",
      "hookrelay.limits.api.burst=3",
    })
class RateLimitIntegrationTest {

  /** A clock the test moves by hand. */
  static final class MutableClock extends Clock {
    private final AtomicReference<Instant> now =
        new AtomicReference<>(Instant.parse("2030-01-01T00:00:00Z"));

    void advance(Duration d) {
      now.updateAndGet(i -> i.plus(d));
    }

    @Override
    public java.time.ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now.get();
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class ClockConfig {
    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock();
    }
  }

  @org.springframework.boot.test.web.server.LocalServerPort int port;
  @Autowired MutableClock clock;
  @Autowired MeterRegistry registry;

  @BeforeEach
  void refillBuckets() {
    clock.advance(Duration.ofHours(1));
  }

  /** Plain JDK client: the Apache client behind TestRestTemplate retries 429 responses. */
  private ResponseEntity<String> get(String path, String key) {
    try {
      java.net.http.HttpRequest.Builder b =
          java.net.http.HttpRequest.newBuilder(
              java.net.URI.create("http://localhost:" + port + path));
      if (key != null) {
        b.header("Authorization", "Bearer " + key);
      }
      java.net.http.HttpResponse<String> r =
          java.net.http.HttpClient.newHttpClient()
              .send(b.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
      HttpHeaders headers = new HttpHeaders();
      r.headers().map().forEach(headers::addAll);
      return ResponseEntity.status(r.statusCode()).headers(headers).body(r.body());
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void burstThenTooManyRequests() {
    for (int i = 0; i < 3; i++) {
      assertThat(get("/api/v1/endpoints", API_KEY).getStatusCode().value()).isEqualTo(200);
    }
    ResponseEntity<String> r = get("/api/v1/endpoints", API_KEY);
    assertThat(r.getStatusCode().value()).isEqualTo(429);
    assertThat(r.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
    assertThat(r.getHeaders().getFirst("X-Request-Id")).isNotBlank();
    assertThat(r.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    assertThat(r.getBody())
        .contains("\"title\":\"Too Many Requests\"")
        .contains("\"status\":429")
        .contains("\"detail\":\"Rate limit exceeded for this API key\"");
  }

  @Test
  void tokensRefillOverTime() {
    for (int i = 0; i < 3; i++) {
      get("/api/v1/endpoints", API_KEY);
    }
    assertThat(get("/api/v1/endpoints", API_KEY).getStatusCode().value()).isEqualTo(429);
    clock.advance(Duration.ofSeconds(1));
    assertThat(get("/api/v1/endpoints", API_KEY).getStatusCode().value()).isEqualTo(200);
    assertThat(get("/api/v1/endpoints", API_KEY).getStatusCode().value()).isEqualTo(429);
  }

  @Test
  void keysAreIsolated() {
    for (int i = 0; i < 4; i++) {
      get("/api/v1/endpoints", API_KEY);
    }
    assertThat(get("/api/v1/endpoints", API_KEY).getStatusCode().value()).isEqualTo(429);
    assertThat(get("/api/v1/endpoints", ADMIN_API_KEY).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void actuatorAndAnonymousAreNotLimited() {
    for (int i = 0; i < 10; i++) {
      assertThat(get("/actuator/health", null).getStatusCode().value()).isEqualTo(200);
    }
    for (int i = 0; i < 10; i++) {
      assertThat(get("/api/v1/endpoints", null).getStatusCode().value()).isEqualTo(401);
    }
  }

  @Test
  void metricIncrementsPerKeyName() {
    double before = counter();
    StringBuilder codes = new StringBuilder();
    for (int i = 0; i < 5; i++) {
      codes.append(get("/api/v1/endpoints", API_KEY).getStatusCode().value()).append(' ');
    }
    assertThat(codes.toString()).isEqualTo("200 200 200 429 429 ");
    assertThat(counter() - before).isEqualTo(2.0);
  }

  private double counter() {
    return registry.find("hookrelay.api.rate_limited").counters().stream()
        .filter(c -> !"admin".equals(c.getId().getTag("key")))
        .mapToDouble(io.micrometer.core.instrument.Counter::count)
        .max()
        .orElse(0);
  }
}
