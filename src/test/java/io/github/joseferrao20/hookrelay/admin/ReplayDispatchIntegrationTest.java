package io.github.joseferrao20.hookrelay.admin;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.github.joseferrao20.hookrelay.TestAuthConfiguration;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.dispatch.DeliveryMessage;
import io.github.joseferrao20.hookrelay.dispatch.DispatchConfig;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.event.Event;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** Retry and replay through the real poller, queue and worker. */
@Import({TestcontainersConfiguration.class, TestAuthConfiguration.class})
@SpringBootTest(
    properties = {
      "hookrelay.dispatch.enabled=true",
      "hookrelay.dispatch.poll-interval=200ms",
      "hookrelay.dispatch.connect-timeout=1s",
      "hookrelay.dispatch.request-timeout=1s",
      "hookrelay.dispatch.lease=30s",
      "hookrelay.retry.max-attempts=3",
      "hookrelay.retry.initial-delay=200ms",
      "hookrelay.retry.max-delay=1s",
      "hookrelay.retry.jitter=0"
    })
@AutoConfigureMockMvc
class ReplayDispatchIntegrationTest extends AdminTestBase {

  @RegisterExtension
  static WireMockExtension wm =
      WireMockExtension.newInstance()
          .options(
              com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig()
                  .dynamicPort())
          .build();

  @Autowired RabbitTemplate rabbit;

  @BeforeEach
  void resetWireMock() {
    wm.resetAll();
  }

  private void awaitStatus(UUID id, String status) {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(statusOf(id)).isEqualTo(status));
  }

  private Map<String, Object> row(UUID id) {
    return jdbc.queryForMap("SELECT * FROM deliveries WHERE id = ?", id);
  }

  @Test
  void deadDeliveryIsRetriedToSuccessOnTheSameId() throws Exception {
    wm.stubFor(post(urlEqualTo("/ok")).willReturn(aResponse().withStatus(200)));
    Endpoint ep = endpoint(wm.baseUrl() + "/ok", true);
    Event ev = event("order.created", Instant.now());
    UUID id = delivery(ev, ep, "DEAD", 3, Instant.now());

    mvcRetry(id);
    awaitStatus(id, "SUCCEEDED");

    Map<String, Object> r = row(id);
    assertThat(r.get("attempt_count")).isEqualTo(4);
    assertThat(r.get("attempt_offset")).isEqualTo(3);
    wm.verify(
        1,
        postRequestedFor(urlEqualTo("/ok"))
            .withHeader("Hookrelay-Delivery-Id", equalTo(id.toString()))
            .withHeader("Hookrelay-Attempt", equalTo("4")));
    assertThat(
            jdbc.queryForList(
                "SELECT attempt_number FROM delivery_attempts WHERE delivery_id = ?",
                Integer.class,
                id))
        .containsExactly(4);
    List<LoggedRequest> sent = wm.findAll(postRequestedFor(urlEqualTo("/ok")));
    assertThat(sent.get(0).getHeader("Hookrelay-Replay-Of")).isNull();
  }

  @Test
  void aRetriedDeliveryGetsAFreshBudgetThenDiesAgain() throws Exception {
    wm.stubFor(post(urlEqualTo("/down")).willReturn(aResponse().withStatus(500)));
    Endpoint ep = endpoint(wm.baseUrl() + "/down", true);
    UUID id = delivery(event("order.created", Instant.now()), ep, "DEAD", 10, Instant.now());

    mvcRetry(id);
    awaitStatus(id, "DEAD");

    Map<String, Object> r = row(id);
    assertThat(r.get("attempt_count")).isEqualTo(13);
    assertThat((String) r.get("last_error")).endsWith("(gave up after 3 attempts)");
    assertThat(
            jdbc.queryForList(
                "SELECT attempt_number FROM delivery_attempts WHERE delivery_id = ?"
                    + " ORDER BY attempt_number",
                Integer.class,
                id))
        .containsExactly(11, 12, 13);
    wm.verify(3, postRequestedFor(urlEqualTo("/down")));
  }

  @Test
  void anInFlightStaleMessageIsDroppedAfterTheRetry() throws Exception {
    wm.stubFor(post(urlEqualTo("/stale")).willReturn(aResponse().withStatus(200)));
    Endpoint ep = endpoint(wm.baseUrl() + "/stale", true);
    UUID id = delivery(event("order.created", Instant.now()), ep, "FAILED", 2, Instant.now());
    long oldVersion = ((Number) row(id).get("version")).longValue();
    // An idle FAILED delivery whose automatic retry is scheduled later (no attempt in flight, so
    // the operator retry is allowed); the future next_attempt_at keeps the poller away from it.
    jdbc.update(
        "UPDATE deliveries SET locked_until = NULL, next_attempt_at = now() + interval '1 hour'"
            + " WHERE id = ?",
        id);
    mvcRetry(id);
    jdbc.update(
        "UPDATE deliveries SET locked_until = now() + interval '1 hour',"
            + " next_attempt_at = now() + interval '1 hour' WHERE id = ?",
        id);
    // requeue cleared the lease then we re-set it; the version moved past the in-flight message
    assertThat(((Number) row(id).get("version")).longValue()).isGreaterThan(oldVersion);

    rabbit.convertAndSend(
        DispatchConfig.EXCHANGE, DispatchConfig.ROUTING_KEY, new DeliveryMessage(id, oldVersion));
    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> rabbit.execute(ch -> ch.messageCount(DispatchConfig.QUEUE)) == 0);
    Thread.sleep(500);
    assertThat(wm.getAllServeEvents()).isEmpty();
    assertThat(row(id).get("attempt_count")).isEqualTo(2);
    assertThat(row(id).get("status")).isEqualTo("PENDING");
  }

  @Test
  void replayAfterSuccessSendsAGetNewDeliveryIdWithReplayOfHeader() throws Exception {
    wm.stubFor(post(urlEqualTo("/again")).willReturn(aResponse().withStatus(200)));
    Endpoint ep = endpoint(wm.baseUrl() + "/again", true, "order.created");
    Event ev = event("order.created", Instant.now());
    UUID original = delivery(ev, ep, "SUCCEEDED", 1, Instant.now());

    JsonNode body =
        json.readTree(
            mvc.perform(postEmpty("/api/v1/events/" + ev.getId() + "/replay"))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString());
    UUID replayId = UUID.fromString(body.get("deliveries").get(0).get("id").asText());
    assertThat(replayId).isNotEqualTo(original);
    assertThat(body.get("deliveries").get(0).get("replayOf").asText())
        .isEqualTo(original.toString());

    awaitStatus(replayId, "SUCCEEDED");
    wm.verify(
        1,
        postRequestedFor(urlEqualTo("/again"))
            .withHeader("Hookrelay-Delivery-Id", equalTo(replayId.toString()))
            .withHeader("Hookrelay-Replay-Of", equalTo(original.toString()))
            .withHeader("Hookrelay-Event-Id", equalTo(ev.getId().toString()))
            .withHeader("Hookrelay-Attempt", equalTo("1")));
    assertThat(statusOf(original)).isEqualTo("SUCCEEDED");
    assertThat(row(original).get("attempt_count")).isEqualTo(1);
  }

  private void mvcRetry(UUID id) throws Exception {
    mvc.perform(postEmpty("/api/v1/deliveries/" + id + "/retry")).andExpect(status().isAccepted());
  }
}
