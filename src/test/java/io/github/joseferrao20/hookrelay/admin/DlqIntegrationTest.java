package io.github.joseferrao20.hookrelay.admin;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.github.joseferrao20.hookrelay.TestAuthConfiguration;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.dispatch.DeliveryMessage;
import io.github.joseferrao20.hookrelay.dispatch.DispatchConfig;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.event.Event;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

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
class DlqIntegrationTest extends AdminTestBase {

  @RegisterExtension
  static WireMockExtension wm =
      WireMockExtension.newInstance()
          .options(
              com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig()
                  .dynamicPort())
          .build();

  @Autowired RabbitTemplate rabbit;

  @BeforeEach
  void emptyDlq() {
    wm.resetAll();
    rabbit.execute(ch -> ch.queuePurge(DispatchConfig.DLQ));
  }

  private long depth() {
    return rabbit.execute(ch -> ch.messageCount(DispatchConfig.DLQ));
  }

  private void deadLetter(Object message) {
    rabbit.convertAndSend(DispatchConfig.DLX, DispatchConfig.DEAD_ROUTING_KEY, message);
  }

  private void awaitDepth(long expected) {
    await().atMost(Duration.ofSeconds(10)).until(() -> depth() == expected);
  }

  @Test
  void peekShowsPoisonMessagesWithoutConsumingThem() throws Exception {
    rabbit.send(
        DispatchConfig.DLX,
        DispatchConfig.DEAD_ROUTING_KEY,
        new Message("{not json ".concat("x".repeat(300)).getBytes(), new MessageProperties()));
    awaitDepth(1);

    for (int i = 0; i < 2; i++) {
      mvc.perform(admin(get("/api/v1/admin/dlq?limit=5")))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.depth").value(1))
          .andExpect(jsonPath("$.messages.length()").value(1))
          .andExpect(jsonPath("$.messages[0].deliveryId").value(org.hamcrest.Matchers.nullValue()))
          .andExpect(jsonPath("$.messages[0].version").value(org.hamcrest.Matchers.nullValue()))
          .andExpect(jsonPath("$.messages[0].deadReason").value("unknown"))
          .andExpect(
              jsonPath("$.messages[0].bodyPreview")
                  .value(org.hamcrest.Matchers.startsWith("{not json")));
    }
    awaitDepth(1);
    String preview =
        json.readTree(
                mvc.perform(admin(get("/api/v1/admin/dlq")))
                    .andReturn()
                    .getResponse()
                    .getContentAsString())
            .get("messages")
            .get(0)
            .get("bodyPreview")
            .asText();
    assertThat(preview).hasSize(200);
  }

  @Test
  void peekReadsTheIdsOfAWellFormedMessage() throws Exception {
    UUID id = UUID.randomUUID();
    deadLetter(new DeliveryMessage(id, 7));
    awaitDepth(1);
    mvc.perform(admin(get("/api/v1/admin/dlq")))
        .andExpect(jsonPath("$.messages[0].deliveryId").value(id.toString()))
        .andExpect(jsonPath("$.messages[0].version").value(7));
  }

  @Test
  void dlqRoutesNeedTheAdminKey() throws Exception {
    mvc.perform(get("/api/v1/admin/dlq")).andExpect(status().isForbidden());
    mvc.perform(postJson("/api/v1/admin/dlq/redrive", "{}")).andExpect(status().isForbidden());
    mvc.perform(postJson("/api/v1/admin/dlq/purge", "{\"confirm\":\"PURGE\"}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void redriveEmptiesTheDlqAndStaleMessagesCauseNoSend() throws Exception {
    wm.stubFor(post(urlEqualTo("/dlq")).willReturn(aResponse().withStatus(200)));
    Endpoint ep = endpoint(wm.baseUrl() + "/dlq", true);
    Event ev = event("order.created", Instant.now());
    UUID stale = delivery(ev, ep, "PENDING", 0, Instant.now());
    long staleVersion =
        jdbc.queryForObject("SELECT version FROM deliveries WHERE id = ?", Long.class, stale);
    deadLetter(new DeliveryMessage(stale, staleVersion + 9));
    deadLetter(new DeliveryMessage(UUID.randomUUID(), 1));
    awaitDepth(2);

    mvc.perform(admin(postJson("/api/v1/admin/dlq/redrive", "{\"limit\":100}")))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.redriven").value(2));
    awaitDepth(0);
    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> rabbit.execute(ch -> ch.messageCount(DispatchConfig.QUEUE)) == 0);
    Thread.sleep(500);
    assertThat(wm.getAllServeEvents()).isEmpty();
    assertThat(statusOf(stale)).isEqualTo("PENDING");
    assertThat(auditCount("dlq.redrive")).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT details->>'redriven' FROM audit_log WHERE action = 'dlq.redrive'",
                String.class))
        .isEqualTo("2");
  }

  @Test
  void redriveHonoursTheLimitAndAMatchingMessageIsDelivered() throws Exception {
    wm.stubFor(post(urlEqualTo("/dlq2")).willReturn(aResponse().withStatus(200)));
    Endpoint ep = endpoint(wm.baseUrl() + "/dlq2", true);
    UUID id = delivery(event("order.created", Instant.now()), ep, "PENDING", 0, Instant.now());
    // due in the future: the poller leaves it alone, the redriven message is the only trigger
    jdbc.update(
        "UPDATE deliveries SET next_attempt_at = now() + interval '1 hour' WHERE id = ?", id);
    long version =
        jdbc.queryForObject("SELECT version FROM deliveries WHERE id = ?", Long.class, id);
    deadLetter(new DeliveryMessage(id, version));
    deadLetter(new DeliveryMessage(UUID.randomUUID(), 1));
    awaitDepth(2);

    mvc.perform(admin(postJson("/api/v1/admin/dlq/redrive", "{\"limit\":1}")))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.redriven").value(1));
    awaitDepth(1);
    mvc.perform(admin(postJson("/api/v1/admin/dlq/redrive", "{\"limit\":10}")))
        .andExpect(jsonPath("$.redriven").value(1));
    awaitDepth(0);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(statusOf(id)).isEqualTo("SUCCEEDED"));
  }

  @Test
  void purgeNeedsTheExactConfirmation() throws Exception {
    deadLetter(new DeliveryMessage(UUID.randomUUID(), 1));
    deadLetter(new DeliveryMessage(UUID.randomUUID(), 2));
    awaitDepth(2);

    mvc.perform(admin(postJson("/api/v1/admin/dlq/purge", "{}")))
        .andExpect(status().isBadRequest());
    mvc.perform(admin(postJson("/api/v1/admin/dlq/purge", "{\"confirm\":\"purge\"}")))
        .andExpect(status().isBadRequest());
    assertThat(depth()).isEqualTo(2);
    assertThat(auditCount("dlq.purge")).isZero();

    mvc.perform(admin(postJson("/api/v1/admin/dlq/purge", "{\"confirm\":\"PURGE\"}")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.purged").value(2));
    awaitDepth(0);
    assertThat(auditCount("dlq.purge")).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT target_type FROM audit_log WHERE action = 'dlq.purge'", String.class))
        .isEqualTo("dlq");
  }
}
