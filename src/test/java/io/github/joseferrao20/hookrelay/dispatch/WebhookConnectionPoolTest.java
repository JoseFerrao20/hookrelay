package io.github.joseferrao20.hookrelay.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.security.SsrfGuard;
import java.net.InetAddress;
import java.time.Duration;
import java.util.Set;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.junit.jupiter.api.Test;

class WebhookConnectionPoolTest {

  private static DispatchProperties props(int consumers) {
    return new DispatchProperties(
        true,
        Duration.ofSeconds(1),
        100,
        Duration.ofSeconds(60),
        Duration.ofSeconds(5),
        Duration.ofSeconds(10),
        consumers,
        20);
  }

  @Test
  void poolAllowsOneConnectionPerConsumerEvenForASingleReceiverHost() throws Exception {
    // Apache's defaults (5 per route, 25 total) would cap sends to one receiver host at 5 in
    // parallel whatever the number of consumers; each consumer sends one request at a time.
    SsrfGuard guard = new SsrfGuard(true, Set.of(), InetAddress::getAllByName);
    try (PoolingHttpClientConnectionManager pool =
        DispatchConfig.webhookConnectionManager(props(16), guard)) {
      assertThat(pool.getDefaultMaxPerRoute()).isEqualTo(16);
      assertThat(pool.getMaxTotal()).isEqualTo(16);
    }
  }
}
