package io.github.joseferrao20.hookrelay.apikey;

import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.get;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.ObjectMapper;

/** A database key is rate-limited by its name, like a configuration key. */
@Import(TestcontainersConfiguration.class)
@AutoConfigureTestRestTemplate
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "hookrelay.dispatch.enabled=false",
      "hookrelay.limits.api.rate=0.001",
      "hookrelay.limits.api.burst=3"
    })
class ApiKeyRateLimitIntegrationTest {

  @Autowired TestRestTemplate rest;
  @Autowired ObjectMapper json;
  @Autowired MeterRegistry registry;
  @LocalServerPort int port;

  /** A client that does not retry 429 by itself. */
  private int status(String key) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/endpoints"))
            .header("Authorization", "Bearer " + key)
            .build();
    return HttpClient.newHttpClient()
        .send(request, HttpResponse.BodyHandlers.discarding())
        .statusCode();
  }

  @Test
  void aDatabaseKeyIsLimitedByItsName() throws Exception {
    String key =
        json.readTree(
                ApiKeySupport.create(rest, "limited-client", "API", ApiKeySupport.ADMIN).getBody())
            .get("key")
            .asString();
    int limited = 0;
    for (int i = 0; i < 8; i++) {
      int s = status(key);
      if (s == 429) {
        limited++;
      } else {
        assertThat(s).isEqualTo(200);
      }
    }
    assertThat(limited).isGreaterThan(0);
    assertThat(
            registry
                .get("hookrelay.api.rate_limited")
                .tag("key", "limited-client")
                .counter()
                .count())
        .isEqualTo(limited);
    // the configuration admin key has its own bucket
    assertThat(get(rest, "/api/v1/admin/api-keys", ApiKeySupport.ADMIN).getStatusCode().value())
        .isEqualTo(200);
  }
}
