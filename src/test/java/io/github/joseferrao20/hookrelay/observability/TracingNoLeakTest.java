package io.github.joseferrao20.hookrelay.observability;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.common.SecretCipher;
import io.github.joseferrao20.hookrelay.delivery.Delivery;
import io.github.joseferrao20.hookrelay.delivery.DeliveryRepository;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.endpoint.EndpointRepository;
import io.github.joseferrao20.hookrelay.event.Event;
import io.github.joseferrao20.hookrelay.event.EventRepository;
import io.micrometer.tracing.Tracer;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.ObjectMapper;

/** With tracing on, no trace context may reach the receiver of a webhook. */
@Import({
  TestcontainersConfiguration.class,
  io.github.joseferrao20.hookrelay.TestAuthConfiguration.class
})
@AutoConfigureMetrics
@AutoConfigureTracing
@SpringBootTest(
    properties = {
      "management.tracing.enabled=true",
      "management.tracing.sampling.probability=1.0",
      "management.otlp.tracing.export.enabled=false",
      "hookrelay.dispatch.enabled=true",
      "hookrelay.dispatch.poll-interval=200ms",
    })
class TracingNoLeakTest {

  @RegisterExtension
  static WireMockExtension wm =
      WireMockExtension.newInstance()
          .options(WireMockConfiguration.wireMockConfig().dynamicPort())
          .build();

  @Autowired ApplicationContext context;
  @Autowired ObjectMapper json;
  @Autowired EndpointRepository endpoints;
  @Autowired EventRepository events;
  @Autowired DeliveryRepository deliveries;
  @Autowired SecretCipher cipher;

  @Test
  void webhookRequestCarriesNoTraceHeaders() throws Exception {
    assertThat(context.getBeanNamesForType(Tracer.class)).isNotEmpty();
    wm.stubFor(post(urlEqualTo("/trace")).willReturn(aResponse().withStatus(200)));
    Instant now = Instant.now();
    UUID id = UUID.randomUUID();
    Endpoint endpoint =
        endpoints.save(
            new Endpoint(
                id,
                "http://localhost:" + wm.getPort() + "/trace",
                null,
                cipher.encrypt(id, "whsec_x"),
                true,
                Set.of("*"),
                now));
    Event event = events.save(new Event("a.b", json.readTree("{}"), null, now));
    deliveries.save(new Delivery(event.getId(), endpoint.getId(), now.minusSeconds(1)));

    await().atMost(Duration.ofSeconds(20)).until(() -> !wm.getAllServeEvents().isEmpty());

    LoggedRequest request = wm.getAllServeEvents().get(0).getRequest();
    assertThat(request.getHeaders().getHeader("traceparent").isPresent()).isFalse();
    assertThat(request.getHeaders().getHeader("tracestate").isPresent()).isFalse();
    assertThat(request.getHeaders().getHeader("b3").isPresent()).isFalse();
    assertThat(request.getHeaders().getHeader("X-B3-TraceId").isPresent()).isFalse();
    assertThat(request.getHeaders().getHeader("Hookrelay-Delivery-Id").isPresent()).isTrue();
  }
}
