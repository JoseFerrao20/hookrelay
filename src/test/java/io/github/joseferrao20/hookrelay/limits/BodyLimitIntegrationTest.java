package io.github.joseferrao20.hookrelay.limits;

import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.API_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "hookrelay.dispatch.enabled=false",
      "hookrelay.retention.enabled=false",
      "hookrelay.limits.max-body-bytes=1000",
    })
class BodyLimitIntegrationTest {

  @LocalServerPort int port;
  @Autowired MeterRegistry registry;

  private static String eventBody(int totalBytes) {
    String prefix = "{\"eventType\":\"a.b\",\"payload\":{\"p\":\"";
    String suffix = "\"}}";
    return prefix + "x".repeat(totalBytes - prefix.length() - suffix.length()) + suffix;
  }

  private HttpResponse<String> post(String body, boolean chunked) throws Exception {
    HttpRequest.BodyPublisher publisher =
        chunked
            ? HttpRequest.BodyPublishers.ofInputStream(
                () -> new ByteArrayInputStream(body.getBytes()))
            : HttpRequest.BodyPublishers.ofString(body);
    HttpRequest req =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/events"))
            .header("Authorization", "Bearer " + API_KEY)
            .header("Content-Type", "application/json")
            .POST(publisher)
            .build();
    return HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void largeContentLengthIs413() throws Exception {
    double before = registry.counter("hookrelay.api.payload_too_large").count();
    HttpResponse<String> r = post(eventBody(2000), false);
    assertThat(r.statusCode()).isEqualTo(413);
    assertThat(r.body())
        .contains("\"title\":\"Payload Too Large\"")
        .contains("\"detail\":\"Request body exceeds 1000 bytes\"");
    assertThat(registry.counter("hookrelay.api.payload_too_large").count() - before).isEqualTo(1.0);
  }

  @Test
  void largeChunkedBodyIs413() throws Exception {
    HttpResponse<String> r = post(eventBody(5000), true);
    assertThat(r.statusCode()).isEqualTo(413);
  }

  @Test
  void justUnderTheLimitPasses() throws Exception {
    assertThat(post(eventBody(1000), false).statusCode()).isIn(201, 202);
    assertThat(post(eventBody(1000), true).statusCode()).isIn(201, 202);
    assertThat(post(eventBody(1001), true).statusCode()).isEqualTo(413);
  }
}
