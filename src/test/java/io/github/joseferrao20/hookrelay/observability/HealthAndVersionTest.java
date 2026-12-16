package io.github.joseferrao20.hookrelay.observability;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.ADMIN_API_KEY;
import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.API_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.dispatch.WebhookSender;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

@Import(TestcontainersConfiguration.class)
@AutoConfigureTestRestTemplate
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"hookrelay.dispatch.enabled=false", "hookrelay.retention.enabled=false"})
class HealthAndVersionTest {

  @RegisterExtension
  static WireMockExtension wm =
      WireMockExtension.newInstance()
          .options(
              com.github.tomakehurst.wiremock.core.WireMockConfiguration.options().dynamicPort())
          .build();

  @Autowired TestRestTemplate rest;
  @Autowired WebhookSender sender;

  private ResponseEntity<String> get(String path, String key) {
    HttpHeaders headers = new HttpHeaders();
    if (key != null) {
      headers.setBearerAuth(key);
    }
    return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
  }

  @Test
  void anonymousAndNormalKeysSeeOnlyTheStatus() {
    for (String key : new String[] {null, API_KEY}) {
      ResponseEntity<String> r = get("/actuator/health", key);
      assertThat(r.getStatusCode().value()).isEqualTo(200);
      assertThat(r.getBody()).contains("\"status\":\"UP\"").doesNotContain("components");
    }
  }

  @Test
  void adminSeesComponents() {
    ResponseEntity<String> r = get("/actuator/health", ADMIN_API_KEY);
    assertThat(r.getBody()).contains("\"components\"").contains("\"db\"");
  }

  @Test
  void infoShowsTheVersion() {
    assertThat(get("/actuator/info", null).getBody()).contains("\"version\":\"0.2.0\"");
  }

  @Test
  void webhookUserAgentCarriesTheVersion() throws Exception {
    wm.stubFor(post(urlEqualTo("/ua")).willReturn(aResponse().withStatus(200)));
    sender.send(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "a.b",
        1,
        wm.baseUrl() + "/ua",
        new ObjectMapper().readTree("{}"),
        List.of("whsec_test"));
    wm.verify(
        postRequestedFor(urlEqualTo("/ua")).withHeader("User-Agent", equalTo("hookrelay/0.2.0")));
  }
}
