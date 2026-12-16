package io.github.joseferrao20.hookrelay.limits;

import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.API_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;

@Import(TestcontainersConfiguration.class)
@AutoConfigureTestRestTemplate
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "hookrelay.dispatch.enabled=false",
      "hookrelay.retention.enabled=false",
      "hookrelay.limits.api.enabled=false",
      "hookrelay.limits.api.rate=1",
      "hookrelay.limits.api.burst=1",
    })
class RateLimitDisabledTest {

  @Autowired TestRestTemplate rest;

  @Test
  void noLimitWhenDisabled() {
    HttpHeaders headers = new HttpHeaders();
    headers.setBearerAuth(API_KEY);
    for (int i = 0; i < 10; i++) {
      assertThat(
              rest.exchange(
                      "/api/v1/endpoints", HttpMethod.GET, new HttpEntity<>(headers), String.class)
                  .getStatusCode()
                  .value())
          .isEqualTo(200);
    }
  }
}
