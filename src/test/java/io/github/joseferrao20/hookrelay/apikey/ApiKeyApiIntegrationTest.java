package io.github.joseferrao20.hookrelay.apikey;

import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.ADMIN;
import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.BASE;
import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.NORMAL;
import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.call;
import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.create;
import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.created;
import static io.github.joseferrao20.hookrelay.apikey.ApiKeySupport.get;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.observability.MetricsSampler;
import io.github.joseferrao20.hookrelay.security.ApiKeys;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Admin API and authentication with database keys (default cache TTL of 10 s). */
@Import(TestcontainersConfiguration.class)
@AutoConfigureTestRestTemplate
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"hookrelay.dispatch.enabled=false", "hookrelay.observability.sample-interval=1h"})
class ApiKeyApiIntegrationTest {

  @Autowired TestRestTemplate rest;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate jdbc;
  @Autowired MeterRegistry registry;
  @Autowired MetricsSampler sampler;
  @MockitoSpyBean ApiKeyRepository repository;

  @BeforeEach
  void clean() {
    jdbc.execute("TRUNCATE api_keys");
    jdbc.execute("TRUNCATE audit_log");
  }

  private static String uniq(String prefix) {
    return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
  }

  private JsonNode body(ResponseEntity<String> r) throws Exception {
    return json.readTree(r.getBody());
  }

  private int status(ResponseEntity<String> r) {
    return r.getStatusCode().value();
  }

  private void insertRow(String name, String role, String key, Instant expiresAt) {
    jdbc.update(
        "INSERT INTO api_keys (id, name, role, key_hash, key_prefix, created_at, created_by,"
            + " expires_at) VALUES (?, ?, ?, ?, ?, now(), 'test', ?)",
        UUID.randomUUID(),
        name,
        role,
        ApiKeyMaterial.hash(key),
        key.substring(0, 10),
        expiresAt == null ? null : Timestamp.from(expiresAt));
  }

  // ---- create -------------------------------------------------------------------------------

  @Test
  void createReturnsTheKeyOnceAndStoresOnlyItsHash() throws Exception {
    ResponseEntity<String> r =
        call(
            rest,
            HttpMethod.POST,
            BASE,
            ADMIN,
            "{\"name\":\"billing-service\",\"role\":\"API\",\"description\":\"Billing, prod\","
                + "\"expiresAt\":\"2099-12-31T00:00:00Z\"}");
    assertThat(status(r)).isEqualTo(201);
    JsonNode b = body(r);
    String id = b.get("id").asString();
    assertThat(r.getHeaders().getLocation().toString()).isEqualTo(BASE + "/" + id);
    String key = b.get("key").asString();
    assertThat(key).matches("^hrk_[A-Za-z0-9_-]{43}$");

    assertThat(b.propertyNames())
        .containsExactly(
            "id",
            "name",
            "role",
            "prefix",
            "description",
            "state",
            "createdAt",
            "createdBy",
            "expiresAt",
            "revokedAt",
            "revokedBy",
            "lastUsedAt",
            "key");
    assertThat(b.get("name").asString()).isEqualTo("billing-service");
    assertThat(b.get("role").asString()).isEqualTo("API");
    assertThat(b.get("prefix").asString()).isEqualTo(key.substring(0, 10));
    assertThat(b.get("description").asString()).isEqualTo("Billing, prod");
    assertThat(b.get("state").asString()).isEqualTo("ACTIVE");
    assertThat(Instant.parse(b.get("createdAt").asString()))
        .isBetween(Instant.now().minusSeconds(30), Instant.now().plusSeconds(30));
    assertThat(b.get("createdBy").asString()).isEqualTo("admin");
    assertThat(b.get("expiresAt").asString()).isEqualTo("2099-12-31T00:00:00Z");
    assertThat(b.get("revokedAt").isNull()).isTrue();
    assertThat(b.get("revokedBy").isNull()).isTrue();
    assertThat(b.get("lastUsedAt").isNull()).isTrue();

    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM api_keys");
    assertThat(row.get("key_hash")).isEqualTo(ApiKeyMaterial.hash(key));
    assertThat(row.get("key_prefix")).isEqualTo(key.substring(0, 10));
    assertThat(row.values().stream().map(String::valueOf)).noneMatch(v -> v.contains(key));

    // the key is never returned again
    for (String path : List.of(BASE, BASE + "/" + id)) {
      String text = get(rest, path, ADMIN).getBody();
      assertThat(text).doesNotContain(key).doesNotContain("\"key\"");
    }
  }

  @Test
  void aNewKeyWorksAccordingToItsRole() throws Exception {
    JsonNode api = created(rest, json, uniq("api"), "API");
    JsonNode adm = created(rest, json, uniq("adm"), "ADMIN");
    String apiKey = api.get("key").asString();
    String admKey = adm.get("key").asString();

    assertThat(status(get(rest, "/api/v1/endpoints", apiKey))).isEqualTo(200);
    assertThat(status(get(rest, BASE, apiKey))).isEqualTo(403);
    assertThat(status(get(rest, BASE, admKey))).isEqualTo(200);
    assertThat(status(get(rest, "/api/v1/endpoints", admKey))).isEqualTo(200);
  }

  @Test
  void validationErrorsAre400() {
    for (String bad :
        List.of(
            "{\"role\":\"API\"}",
            "{\"name\":\"x\"}",
            "{\"name\":\"Bad Name\",\"role\":\"API\"}",
            "{\"name\":\"-lead\",\"role\":\"API\"}",
            "{\"name\":\"" + "a".repeat(41) + "\",\"role\":\"API\"}",
            "{\"name\":\"ok\",\"role\":\"ROOT\"}",
            "{\"name\":\"ok\",\"role\":\"API\",\"expiresAt\":\"2020-01-01T00:00:00Z\"}",
            "{\"name\":\"ok\",\"role\":\"API\",\"description\":\"" + "d".repeat(201) + "\"}")) {
      ResponseEntity<String> r = call(rest, HttpMethod.POST, BASE, ADMIN, bad);
      assertThat(status(r)).as(bad).isEqualTo(400);
      assertThat(r.getBody()).contains("\"errors\"");
    }
    assertThat(jdbc.queryForObject("SELECT count(*) FROM api_keys", Integer.class)).isZero();
  }

  @Test
  void duplicateNamesAre409IncludingConfigurationNames() throws Exception {
    String name = uniq("dup");
    assertThat(status(create(rest, name, "API", ADMIN))).isEqualTo(201);
    assertThat(status(create(rest, name, "ADMIN", ADMIN))).isEqualTo(409);
    // configured names: explicit ("admin") and derived (key-<fingerprint>)
    assertThat(status(create(rest, "admin", "API", ADMIN))).isEqualTo(409);
    assertThat(status(create(rest, ApiKeys.fingerprintName(NORMAL), "API", ADMIN))).isEqualTo(409);
    // a revoked row keeps its name
    JsonNode k = created(rest, json, uniq("gone"), "API");
    call(rest, HttpMethod.POST, BASE + "/" + k.get("id").asString() + "/revoke", ADMIN, null);
    assertThat(status(create(rest, k.get("name").asString(), "API", ADMIN))).isEqualTo(409);
  }

  // ---- revoke -------------------------------------------------------------------------------

  @Test
  void revokeTakesEffectAtOnceAndIsIdempotent() throws Exception {
    JsonNode k = created(rest, json, uniq("rev"), "API");
    String id = k.get("id").asString();
    String key = k.get("key").asString();
    assertThat(status(get(rest, "/api/v1/endpoints", key))).isEqualTo(200); // cached now

    ResponseEntity<String> r =
        call(rest, HttpMethod.POST, BASE + "/" + id + "/revoke", ADMIN, null);
    assertThat(status(r)).isEqualTo(200);
    JsonNode b = body(r);
    assertThat(b.get("state").asString()).isEqualTo("REVOKED");
    assertThat(b.get("revokedBy").asString()).isEqualTo("admin");
    assertThat(b.get("revokedAt").isNull()).isFalse();
    assertThat(b.has("key")).isFalse();
    assertThat(status(get(rest, "/api/v1/endpoints", key))).isEqualTo(401);

    ResponseEntity<String> again =
        call(rest, HttpMethod.POST, BASE + "/" + id + "/revoke", ADMIN, null);
    assertThat(status(again)).isEqualTo(200);
    assertThat(body(again).get("revokedAt")).isEqualTo(b.get("revokedAt"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_log WHERE action = 'api_key.revoke'", Integer.class))
        .isEqualTo(1);

    assertThat(
            status(
                call(
                    rest,
                    HttpMethod.POST,
                    BASE + "/" + UUID.randomUUID() + "/revoke",
                    ADMIN,
                    null)))
        .isEqualTo(404);
    assertThat(status(get(rest, BASE + "/" + UUID.randomUUID(), ADMIN))).isEqualTo(404);
  }

  @Test
  void anAdminKeyMayRevokeItself() throws Exception {
    JsonNode k = created(rest, json, uniq("self"), "ADMIN");
    String key = k.get("key").asString();
    assertThat(
            status(
                call(
                    rest,
                    HttpMethod.POST,
                    BASE + "/" + k.get("id").asString() + "/revoke",
                    key,
                    null)))
        .isEqualTo(200);
    assertThat(status(get(rest, BASE, key))).isEqualTo(401);
  }

  // ---- unknown keys, database down ----------------------------------------------------------

  @Test
  void unknownKeysAre401AndOnlyWellFormedOnesQueryTheDatabase() {
    assertThat(status(get(rest, "/api/v1/endpoints", "hrk_" + "A".repeat(43)))).isEqualTo(401);
    verify(repository).findByHash(anyString());

    org.mockito.Mockito.clearInvocations(repository);
    assertThat(status(get(rest, "/api/v1/endpoints", "short-value"))).isEqualTo(401);
    assertThat(status(get(rest, "/api/v1/endpoints", "hrk_short"))).isEqualTo(401);
    assertThat(status(get(rest, "/api/v1/endpoints", "x".repeat(47)))).isEqualTo(401);
    verify(repository, never()).findByHash(anyString());
  }

  @Test
  void aDatabaseErrorGives401NotAnErrorAndConfigurationKeysKeepWorking() {
    String key = "hrk_" + "B".repeat(43);
    doThrow(new DataAccessResourceFailureException("db down"))
        .when(repository)
        .findByHash(anyString());
    ResponseEntity<String> r = get(rest, "/api/v1/endpoints", key);
    assertThat(status(r)).isEqualTo(401);
    assertThat(r.getBody()).doesNotContain(key);
    assertThat(status(get(rest, "/api/v1/endpoints", NORMAL))).isEqualTo(200);
    assertThat(status(get(rest, BASE, ADMIN))).isEqualTo(200);
  }

  // ---- last_used_at -------------------------------------------------------------------------

  @Test
  void lastUsedAtIsSetAndNotRewrittenWithinSixtySeconds() throws Exception {
    JsonNode k = created(rest, json, uniq("used"), "API");
    UUID id = UUID.fromString(k.get("id").asString());
    String key = k.get("key").asString();
    assertThat(lastUsed(id)).isNull();

    assertThat(status(get(rest, "/api/v1/endpoints", key))).isEqualTo(200);
    Timestamp first = lastUsed(id);
    assertThat(first).isNotNull();

    Thread.sleep(50);
    assertThat(status(get(rest, "/api/v1/endpoints", key))).isEqualTo(200);
    assertThat(lastUsed(id)).isEqualTo(first);

    // another instance (no in-memory throttle) is stopped by the SQL condition
    Instant now = Instant.now();
    repository.touch(id, now, now.minusSeconds(60));
    assertThat(lastUsed(id)).isEqualTo(first);
    // an old value is overwritten
    jdbc.update(
        "UPDATE api_keys SET last_used_at = ? WHERE id = ?",
        Timestamp.from(now.minusSeconds(120)),
        id);
    repository.touch(id, now, now.minusSeconds(60));
    assertThat(lastUsed(id).toInstant())
        .isCloseTo(now, org.assertj.core.api.Assertions.within(1, ChronoUnit.SECONDS));
    assertThat(body(get(rest, BASE + "/" + id, ADMIN)).get("lastUsedAt").isNull()).isFalse();
  }

  private Timestamp lastUsed(UUID id) {
    return jdbc.queryForObject(
        "SELECT last_used_at FROM api_keys WHERE id = ?", Timestamp.class, id);
  }

  // ---- list ---------------------------------------------------------------------------------

  @Test
  void listFiltersOrdersAndPages() throws Exception {
    JsonNode a = created(rest, json, "list-a", "API");
    JsonNode b = created(rest, json, "list-b", "ADMIN");
    JsonNode c = created(rest, json, "list-c", "API");
    call(rest, HttpMethod.POST, BASE + "/" + c.get("id").asString() + "/revoke", ADMIN, null);
    insertRow("list-expired", "API", ApiKeyMaterial.generate(), Instant.now().minusSeconds(60));
    jdbc.update(
        "UPDATE api_keys SET created_at = now() + interval '1 hour' WHERE name = 'list-expired'");

    JsonNode all = body(get(rest, BASE, ADMIN));
    assertThat(all.get("totalElements").asLong()).isEqualTo(4);
    List<String> names =
        all.get("content").valueStream().map(n -> n.get("name").asString()).toList();
    assertThat(names).containsExactly("list-expired", "list-c", "list-b", "list-a");
    // configuration keys are not listed
    assertThat(names).doesNotContain("admin");
    assertThat(all.get("content").valueStream().map(n -> n.get("state").asString()).toList())
        .containsExactly("EXPIRED", "REVOKED", "ACTIVE", "ACTIVE");

    assertThat(namesOf(get(rest, BASE + "?state=ACTIVE", ADMIN)))
        .containsExactly("list-b", "list-a");
    assertThat(namesOf(get(rest, BASE + "?state=REVOKED", ADMIN))).containsExactly("list-c");
    assertThat(namesOf(get(rest, BASE + "?state=EXPIRED", ADMIN))).containsExactly("list-expired");
    assertThat(namesOf(get(rest, BASE + "?role=ADMIN", ADMIN))).containsExactly("list-b");
    assertThat(namesOf(get(rest, BASE + "?role=API&state=ACTIVE", ADMIN)))
        .containsExactly("list-a");

    JsonNode page = body(get(rest, BASE + "?page=1&size=3", ADMIN));
    assertThat(page.get("totalPages").asInt()).isEqualTo(2);
    assertThat(page.get("page").asInt()).isEqualTo(1);
    assertThat(namesOf(get(rest, BASE + "?page=1&size=3", ADMIN))).containsExactly("list-a");
    assertThat(status(get(rest, BASE + "?state=BOGUS", ADMIN))).isEqualTo(400);
    assertThat(a.get("id")).isNotNull();
    assertThat(b.get("id")).isNotNull();
  }

  private List<String> namesOf(ResponseEntity<String> r) throws Exception {
    return body(r).get("content").valueStream().map(n -> n.get("name").asString()).toList();
  }

  // ---- authorization ------------------------------------------------------------------------

  @Test
  void everyEndpointNeedsAnAdminKey() throws Exception {
    JsonNode k = created(rest, json, uniq("authz"), "API");
    String id = k.get("id").asString();
    String body = "{\"name\":\"nope\",\"role\":\"API\"}";
    record Req(HttpMethod method, String path, String body) {}
    List<Req> requests =
        List.of(
            new Req(HttpMethod.POST, BASE, body),
            new Req(HttpMethod.GET, BASE, null),
            new Req(HttpMethod.GET, BASE + "/" + id, null),
            new Req(HttpMethod.POST, BASE + "/" + id + "/revoke", null));
    for (Req q : requests) {
      assertThat(status(call(rest, q.method(), q.path(), null, q.body())))
          .as(q.path())
          .isEqualTo(401);
      assertThat(
              status(
                  call(
                      rest,
                      q.method(),
                      q.path(),
                      "wrong-key-0123456789-0123456789-abcdef",
                      q.body())))
          .isEqualTo(401);
      assertThat(status(call(rest, q.method(), q.path(), NORMAL, q.body())))
          .as(q.path())
          .isEqualTo(403);
      assertThat(status(call(rest, q.method(), q.path(), k.get("key").asString(), q.body())))
          .isEqualTo(403);
    }
    assertThat(
            jdbc.queryForObject("SELECT count(*) FROM api_keys WHERE name = 'nope'", Integer.class))
        .isZero();
    assertThat(body(get(rest, BASE + "/" + id, ADMIN)).get("state").asString()).isEqualTo("ACTIVE");
  }

  // ---- audit --------------------------------------------------------------------------------

  @Test
  void createAndRevokeAreAuditedWithoutKeyMaterial() throws Exception {
    JsonNode k = created(rest, json, "audited", "ADMIN");
    String id = k.get("id").asString();
    call(rest, HttpMethod.POST, BASE + "/" + id + "/revoke", ADMIN, null);

    JsonNode create = body(get(rest, "/api/v1/admin/audit?action=api_key.create", ADMIN));
    JsonNode revoke = body(get(rest, "/api/v1/admin/audit?action=api_key.revoke", ADMIN));
    for (JsonNode page : List.of(create, revoke)) {
      assertThat(page.get("totalElements").asInt()).isEqualTo(1);
      JsonNode e = page.get("content").get(0);
      assertThat(e.get("actor").asString()).isEqualTo("admin");
      assertThat(e.get("targetType").asString()).isEqualTo("api_key");
      assertThat(e.get("targetId").asString()).isEqualTo(id);
      assertThat(e.get("details").get("name").asString()).isEqualTo("audited");
      assertThat(e.get("details").get("role").asString()).isEqualTo("ADMIN");
      String text = e.get("details").toString();
      assertThat(text)
          .doesNotContain(k.get("key").asString())
          .doesNotContain(k.get("prefix").asString())
          .doesNotContain(ApiKeyMaterial.hash(k.get("key").asString()));
    }
    assertThat(create.get("content").get(0).get("details").has("expiresAt")).isFalse();
  }

  @Test
  void auditDetailsCarryExpiresAtOnCreateAndTheActorIsTheKeyName() throws Exception {
    JsonNode adm = created(rest, json, "second-admin", "ADMIN");
    ResponseEntity<String> r =
        call(
            rest,
            HttpMethod.POST,
            BASE,
            adm.get("key").asString(),
            "{\"name\":\"by-second\",\"role\":\"API\",\"expiresAt\":\"2099-01-01T00:00:00Z\"}");
    assertThat(status(r)).isEqualTo(201);
    assertThat(body(r).get("createdBy").asString()).isEqualTo("second-admin");
    JsonNode e =
        body(get(rest, "/api/v1/admin/audit?action=api_key.create&actor=second-admin", ADMIN))
            .get("content")
            .get(0);
    assertThat(e.get("details").get("expiresAt").asString()).isEqualTo("2099-01-01T00:00:00Z");
  }

  // ---- gauge --------------------------------------------------------------------------------

  @Test
  void theGaugeHasAllThreeStatesAlways() throws Exception {
    sampler.sample();
    for (String s : List.of("active", "expired", "revoked")) {
      assertThat(registry.get("hookrelay.api_keys").tag("state", s).gauge().value()).isZero();
    }
    JsonNode a = created(rest, json, "g-a", "API");
    created(rest, json, "g-b", "API");
    call(rest, HttpMethod.POST, BASE + "/" + a.get("id").asString() + "/revoke", ADMIN, null);
    insertRow("g-expired", "API", ApiKeyMaterial.generate(), Instant.now().minusSeconds(5));
    sampler.sample();
    assertThat(registry.get("hookrelay.api_keys").tag("state", "active").gauge().value())
        .isEqualTo(1);
    assertThat(registry.get("hookrelay.api_keys").tag("state", "revoked").gauge().value())
        .isEqualTo(1);
    assertThat(registry.get("hookrelay.api_keys").tag("state", "expired").gauge().value())
        .isEqualTo(1);
  }
}
