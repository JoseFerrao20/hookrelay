package io.github.joseferrao20.hookrelay.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

/** Pins the JSON of the AMQP delivery message, so old and new instances can share a broker. */
class DeliveryMessageWireFormatTest {

  @Test
  void deliveryMessageIsUnchanged() throws Exception {
    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
        .run(
            ctx -> {
              MessageConverter converter =
                  new DispatchConfig().messageConverter(ctx.getBean(JsonMapper.class));
              UUID id = UUID.fromString("44444444-4444-4444-4444-444444444444");
              Message message =
                  converter.toMessage(new DeliveryMessage(id, 7L), new MessageProperties());

              assertThat(new String(message.getBody(), StandardCharsets.UTF_8))
                  .isEqualTo(
                      "{\"deliveryId\":\"44444444-4444-4444-4444-444444444444\",\"version\":7}");
              assertThat(message.getMessageProperties().getContentType())
                  .isEqualTo("application/json");
              assertThat(message.getMessageProperties().getContentEncoding()).isEqualTo("UTF-8");

              assertThat(message.getMessageProperties().getHeaders())
                  .containsEntry("__TypeId__", DeliveryMessage.class.getName());
            });
  }
}
