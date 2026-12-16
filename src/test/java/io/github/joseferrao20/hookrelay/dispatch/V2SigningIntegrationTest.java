package io.github.joseferrao20.hookrelay.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.github.joseferrao20.hookrelay.TestAuthConfiguration;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Secrets stored as v2 values are signed with the same plaintext secrets as v1 values. */
@Import({TestcontainersConfiguration.class, TestAuthConfiguration.class})
@SpringBootTest(
    properties = {
      "hookrelay.dispatch.enabled=true",
      "hookrelay.dispatch.poll-interval=200ms",
      "hookrelay.dispatch.connect-timeout=1s",
      "hookrelay.dispatch.request-timeout=2s",
      "hookrelay.security.secret-encryption-keys=k2:AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=",
      "hookrelay.security.secret-encryption-primary-key-id=k2",
    })
@AutoConfigureMockMvc
class V2SigningIntegrationTest {

  @RegisterExtension
  static WireMockExtension wm =
      WireMockExtension.newInstance()
          .options(WireMockConfiguration.wireMockConfig().dynamicPort())
          .build();

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate jdbc;

  @BeforeEach
  void clean() {
    jdbc.execute(
        "TRUNCATE delivery_attempts, deliveries, events, endpoint_event_types, endpoints CASCADE");
    wm.resetAll();
    wm.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(200)));
  }

  private JsonNode call(
      org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder r)
      throws Exception {
    String body =
        mvc.perform(r)
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return body.isBlank() ? null : json.readTree(body);
  }

  private static boolean verifies(LoggedRequest req, String secret) {
    return WebhookSignature.verify(
        List.of(secret),
        req.getHeader("Hookrelay-Signature"),
        req.getHeader("Hookrelay-Delivery-Id"),
        Long.parseLong(req.getHeader("Hookrelay-Timestamp")),
        req.getBody(),
        Instant.now(),
        WebhookSignature.DEFAULT_TOLERANCE);
  }

  @Test
  void currentAndPreviousSecretsStoredAsV2SignWithTheirPlaintext() throws Exception {
    JsonNode created =
        call(
            post("/api/v1/endpoints")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"url\":\"" + wm.baseUrl() + "/hook\",\"eventTypes\":[\"order.created\"]}"));
    String id = created.get("id").asText();
    String oldSecret = created.get("secret").asText();
    String newSecret =
        call(post("/api/v1/endpoints/" + id + "/secret/rotate")).get("secret").asText();

    assertThat(jdbc.queryForObject("SELECT secret FROM endpoints", String.class))
        .startsWith("v2:k2:");
    assertThat(jdbc.queryForObject("SELECT previous_secret FROM endpoints", String.class))
        .startsWith("v2:k2:");

    call(
        post("/api/v1/events")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"eventType\":\"order.created\",\"payload\":{\"orderId\":42}}"));
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(wm.getAllServeEvents()).hasSize(1));
    LoggedRequest req = wm.getAllServeEvents().get(0).getRequest();

    assertThat(req.getHeader("Hookrelay-Signature").trim().split("\\s+")).hasSize(2);
    assertThat(verifies(req, newSecret)).isTrue();
    assertThat(verifies(req, oldSecret)).isTrue();
    assertThat(verifies(req, "whsec_wrong")).isFalse();
  }
}
