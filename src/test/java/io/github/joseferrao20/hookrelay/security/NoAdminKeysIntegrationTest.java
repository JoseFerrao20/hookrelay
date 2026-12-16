package io.github.joseferrao20.hookrelay.security;

import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.ADMIN_API_KEY;
import static io.github.joseferrao20.hookrelay.TestAuthConfiguration.API_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;

/** With no admin keys configured every admin route answers 403 for everyone. */
@Import(TestcontainersConfiguration.class)
@AutoConfigureTestRestTemplate
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"hookrelay.dispatch.enabled=false", "hookrelay.security.admin-api-keys="})
class NoAdminKeysIntegrationTest {

  @Autowired TestRestTemplate rest;
  @Autowired SecurityProperties properties;

  @Test
  void adminRoutesAreForbiddenForEveryone() {
    assertThat(properties.adminApiKeys()).isEmpty();
    for (String key : List.of(API_KEY, ADMIN_API_KEY)) {
      HttpHeaders headers = new HttpHeaders();
      headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + key);
      var r =
          rest.exchange(
              "/api/v1/admin/audit", HttpMethod.GET, new HttpEntity<>(headers), String.class);
      // The "admin" key is unknown now (401); the normal key is known but not admin (403).
      assertThat(r.getStatusCode().value()).isIn(401, 403);
    }
    HttpHeaders headers = new HttpHeaders();
    headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + API_KEY);
    assertThat(
            rest.exchange(
                    "/api/v1/admin/dlq", HttpMethod.GET, new HttpEntity<>(headers), String.class)
                .getStatusCode()
                .value())
        .isEqualTo(403);
  }
}
