package io.github.joseferrao20.hookrelay.apikey;

import io.github.joseferrao20.hookrelay.TestAuthConfiguration;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Small HTTP helpers shared by the API key integration tests. */
final class ApiKeySupport {

  static final String ADMIN = TestAuthConfiguration.ADMIN_API_KEY;
  static final String NORMAL = TestAuthConfiguration.API_KEY;
  static final String BASE = "/api/v1/admin/api-keys";

  private ApiKeySupport() {}

  static ResponseEntity<String> call(
      TestRestTemplate rest, HttpMethod method, String path, String key, String body) {
    HttpHeaders headers = new HttpHeaders();
    if (key != null) {
      headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + key);
    }
    if (body != null) {
      headers.setContentType(MediaType.APPLICATION_JSON);
    }
    return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
  }

  static ResponseEntity<String> get(TestRestTemplate rest, String path, String key) {
    return call(rest, HttpMethod.GET, path, key, null);
  }

  static ResponseEntity<String> create(
      TestRestTemplate rest, String name, String role, String adminKey) {
    return call(
        rest,
        HttpMethod.POST,
        BASE,
        adminKey,
        "{\"name\":\"" + name + "\",\"role\":\"" + role + "\"}");
  }

  /** Creates a key through the API and returns the response body. */
  static JsonNode created(TestRestTemplate rest, ObjectMapper json, String name, String role)
      throws Exception {
    ResponseEntity<String> r = create(rest, name, role, ADMIN);
    if (r.getStatusCode().value() != 201) {
      throw new IllegalStateException("create failed with " + r.getStatusCode());
    }
    return json.readTree(r.getBody());
  }
}
