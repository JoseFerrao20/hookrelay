package io.github.joseferrao20.hookrelay.apikey;

import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.get;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** With {@code api-key-cache-ttl=0} a change written straight to the database is seen at once. */
@Import(TestcontainersConfiguration.class)
@AutoConfigureTestRestTemplate
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"hookrelay.dispatch.enabled=false", "hookrelay.security.api-key-cache-ttl=0"})
class ApiKeyNoCacheIntegrationTest {

  @Autowired TestRestTemplate rest;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate jdbc;

  @Test
  void aDatabaseRevocationIsSeenOnTheNextRequest() throws Exception {
    String name = "nc-" + UUID.randomUUID().toString().substring(0, 8);
    var r = ApiKeySupport.create(rest, name, "API", ApiKeySupport.ADMIN);
    String key = json.readTree(r.getBody()).get("key").asString();
    assertThat(get(rest, "/api/v1/endpoints", key).getStatusCode().value()).isEqualTo(200);

    jdbc.update(
        "UPDATE api_keys SET revoked_at = now(), revoked_by = 'other' WHERE name = ?", name);
    assertThat(get(rest, "/api/v1/endpoints", key).getStatusCode().value()).isEqualTo(401);
  }
}
