package io.github.joseferrao20.hookrelay.event;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.delivery.DeliveryStatus;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pins the JSON wire format of an API response, field order included. It must stay identical to the
 * Spring Boot 3 / Jackson 2 output.
 */
class EventWireFormatTest {

  @Test
  void eventResponseSerialisesExactlyAsBeforeJackson3() {
    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
        .run(
            ctx -> {
              JsonMapper mapper = ctx.getBean(JsonMapper.class);
              UUID id = UUID.fromString("11111111-1111-1111-1111-111111111111");
              UUID deliveryId = UUID.fromString("22222222-2222-2222-2222-222222222222");
              UUID endpointId = UUID.fromString("33333333-3333-3333-3333-333333333333");
              var payload =
                  mapper.readTree(
                      "{\"zeta\":1,\"order\":{\"id\":42,\"items\":[\"a\",\"b\"],\"total\":19.9,"
                          + "\"note\":null},\"alpha\":true}");
              EventResponse response =
                  new EventResponse(
                      id,
                      "order.created",
                      payload,
                      null,
                      Instant.parse("2030-01-01T12:00:00.123456Z"),
                      List.of(
                          new EventDeliveryResponse(
                              deliveryId, endpointId, DeliveryStatus.PENDING)));

              assertThat(mapper.writeValueAsString(response))
                  .isEqualTo(
                      "{\"id\":\"11111111-1111-1111-1111-111111111111\","
                          + "\"eventType\":\"order.created\","
                          + "\"payload\":{\"zeta\":1,\"order\":{\"id\":42,\"items\":[\"a\",\"b\"],"
                          + "\"total\":19.9,\"note\":null},\"alpha\":true},"
                          + "\"idempotencyKey\":null,"
                          + "\"createdAt\":\"2030-01-01T12:00:00.123456Z\","
                          + "\"deliveries\":[{\"id\":\"22222222-2222-2222-2222-222222222222\","
                          + "\"endpointId\":\"33333333-3333-3333-3333-333333333333\","
                          + "\"status\":\"PENDING\"}]}");
            });
  }

  @Test
  void problemDetailSerialisesInTheSpecOrder() {
    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
        .withUserConfiguration(
            io.github.joseferrao20.hookrelay.common.ProblemDetailJsonConfig.class)
        .run(
            ctx -> {
              var problem =
                  org.springframework.http.ProblemDetail.forStatusAndDetail(
                      org.springframework.http.HttpStatus.NOT_FOUND, "Endpoint not found");
              assertThat(ctx.getBean(JsonMapper.class).writeValueAsString(problem))
                  .isEqualTo(
                      "{\"type\":\"about:blank\",\"title\":\"Not Found\",\"status\":404,"
                          + "\"detail\":\"Endpoint not found\"}");
            });
  }

  @Test
  void charactersOutsideTheBmpAreEscapedAsBeforeJackson3() {
    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
        .run(
            ctx -> {
              JsonMapper mapper = ctx.getBean(JsonMapper.class);
              var node = mapper.readTree("{\"uni\":\"a\u00e7\u00e3o \u20ac \ud83d\ude00 <&>\"}");
              assertThat(new String(mapper.writeValueAsBytes(node), StandardCharsets.UTF_8))
                  .isEqualTo("{\"uni\":\"a\u00e7\u00e3o \u20ac \\uD83D\\uDE00 <&>\"}");
            });
  }
}
