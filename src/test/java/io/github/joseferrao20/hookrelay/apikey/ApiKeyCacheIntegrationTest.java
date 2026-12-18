package io.github.joseferrao20.hookrelay.apikey;

import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.ADMIN;
import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.BASE;
import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.call;
import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.get;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Cache behaviour with a TTL of 3 hours and a clock the test moves by hand. */
@Import({TestcontainersConfiguration.class, ApiKeyCacheIntegrationTest.ClockConfig.class})
@AutoConfigureTestRestTemplate
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "hookrelay.dispatch.enabled=false",
      "hookrelay.retention.enabled=false",
      "hookrelay.security.api-key-cache-ttl=3h"
    })
class ApiKeyCacheIntegrationTest {

  static final class MutableClock extends Clock {
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());

    void advance(Duration d) {
      now.updateAndGet(i -> i.plus(d));
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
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

  @Autowired TestRestTemplate rest;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate jdbc;
  @Autowired MutableClock clock;

  private int use(String key) {
    return get(rest, "/api/v1/endpoints", key).getStatusCode().value();
  }

  private String create(String name, String expiresAt) throws Exception {
    String body =
        "{\"name\":\""
            + name
            + "\",\"role\":\"API\""
            + (expiresAt == null ? "" : ",\"expiresAt\":\"" + expiresAt + "\"")
            + "}";
    var r = call(rest, HttpMethod.POST, BASE, ADMIN, body);
    assertThat(r.getStatusCode().value()).isEqualTo(201);
    return json.readTree(r.getBody()).get("key").asString();
  }

  @Test
  void anExpiredKeyIsRejectedEvenWhileCached() throws Exception {
    String name = "exp-" + UUID.randomUUID().toString().substring(0, 8);
    String key = create(name, clock.instant().plus(Duration.ofHours(1)).toString());
    assertThat(use(key)).isEqualTo(200);
    assertThat(use(key)).isEqualTo(200); // served from the cache

    clock.advance(Duration.ofHours(2)); // past expiresAt, inside the 3 h cache TTL
    assertThat(use(key)).isEqualTo(401);
  }

  @Test
  void aRevocationWrittenToTheDatabaseIsSeenOnlyAfterTheTtl() throws Exception {
    String name = "xin-" + UUID.randomUUID().toString().substring(0, 8);
    String key = create(name, null);
    assertThat(use(key)).isEqualTo(200);

    // another instance revoked it: only the database knows
    jdbc.update(
        "UPDATE api_keys SET revoked_at = now(), revoked_by = 'other' WHERE name = ?", name);
    assertThat(use(key)).isEqualTo(200); // still cached

    clock.advance(Duration.ofHours(4));
    assertThat(use(key)).isEqualTo(401);
  }

  @Test
  void missesAreCachedToo() throws Exception {
    String key = ApiKeyMaterial.generate();
    assertThat(use(key)).isEqualTo(401);
    // the key appears in the database (created elsewhere): the cached miss still applies
    jdbc.update(
        "INSERT INTO api_keys (id, name, role, key_hash, key_prefix, created_at, created_by)"
            + " VALUES (?, ?, 'API', ?, ?, now(), 'other')",
        UUID.randomUUID(),
        "late-" + UUID.randomUUID().toString().substring(0, 8),
        ApiKeyMaterial.hash(key),
        key.substring(0, 10));
    assertThat(use(key)).isEqualTo(401);
    clock.advance(Duration.ofHours(4));
    assertThat(use(key)).isEqualTo(200);
  }
}
