package io.github.joseferrao20.hookrelay.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.joseferrao20.hookrelay.TestAuthConfiguration;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.audit.AuditService;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.event.Event;
import io.github.joseferrao20.hookrelay.security.ApiKeys;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

/** Admin API behaviour with the dispatcher off, so deliveries stay in the state the API leaves. */
@Import({TestcontainersConfiguration.class, TestAuthConfiguration.class})
@SpringBootTest(properties = "hookrelay.dispatch.enabled=false")
@AutoConfigureMockMvc
class AdminOperationsIntegrationTest extends AdminTestBase {

  private static final Instant T0 = Instant.parse("2026-03-01T10:00:00Z");

  @Autowired TransactionTemplate tx;
  @Autowired AuditService auditService;
  @Autowired MeterRegistry meters;

  // ---- single retry -------------------------------------------------------------------------

  @Test
  void retryRequeuesWithAFreshBudgetOnTheSameId() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/x", true);
    Event ev = event("order.created", T0);
    UUID id = delivery(ev, ep, "DEAD", 10, T0);
    long versionBefore =
        jdbc.queryForObject("SELECT version FROM deliveries WHERE id = ?", Long.class, id);
    jdbc.update("UPDATE deliveries SET last_error = 'boom' WHERE id = ?", id);

    mvc.perform(postEmpty("/api/v1/deliveries/" + id + "/retry"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.id").value(id.toString()))
        .andExpect(jsonPath("$.status").value("PENDING"))
        .andExpect(jsonPath("$.attemptCount").value(10))
        .andExpect(jsonPath("$.lastError").value("boom"));

    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM deliveries WHERE id = ?", id);
    assertThat(row.get("status")).isEqualTo("PENDING");
    assertThat(row.get("attempt_offset")).isEqualTo(10);
    assertThat(row.get("locked_until")).isNull();
    assertThat(((Number) row.get("version")).longValue()).isEqualTo(versionBefore + 1);
    assertThat(auditCount("delivery.retry")).isEqualTo(1);
  }

  @Test
  void retryFromFailedIsAllowed() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/x", true);
    UUID id = delivery(event("a.b", T0), ep, "FAILED", 2, T0);
    mvc.perform(postEmpty("/api/v1/deliveries/" + id + "/retry")).andExpect(status().isAccepted());
    assertThat(statusOf(id)).isEqualTo("PENDING");
  }

  @Test
  void retryOfAFailedDeliveryWithAnAttemptInFlightConflicts() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/x", true);
    UUID id = delivery(event("a.b", T0), ep, "FAILED", 2, T0);
    jdbc.update(
        "UPDATE deliveries SET locked_until = now() + interval '1 minute' WHERE id = ?", id);
    long version =
        jdbc.queryForObject("SELECT version FROM deliveries WHERE id = ?", Long.class, id);

    mvc.perform(postEmpty("/api/v1/deliveries/" + id + "/retry")).andExpect(status().isConflict());

    assertThat(statusOf(id)).isEqualTo("FAILED");
    assertThat(jdbc.queryForObject("SELECT version FROM deliveries WHERE id = ?", Long.class, id))
        .isEqualTo(version);
    assertThat(auditCount("delivery.retry")).isZero();
  }

  @Test
  void bulkRetrySkipsFailedDeliveriesWithAnAttemptInFlight() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/x", true);
    UUID idle = delivery(event("a.b", T0), ep, "FAILED", 1, T0);
    UUID inFlight = delivery(event("a.b", T0), ep, "FAILED", 1, T0);
    jdbc.update(
        "UPDATE deliveries SET locked_until = now() + interval '1 minute' WHERE id = ?", inFlight);

    mvc.perform(admin(postJson("/api/v1/admin/deliveries/retry", "{\"status\":\"FAILED\"}")))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.requeued").value(1));

    assertThat(statusOf(idle)).isEqualTo("PENDING");
    assertThat(statusOf(inFlight)).isEqualTo("FAILED");
  }

  @Test
  void retryConflictsAndNotFound() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/x", true);
    Event ev = event("a.b", T0);
    for (String state : List.of("SUCCEEDED", "PENDING")) {
      UUID id = delivery(ev, ep, state, 1, T0.plusSeconds(state.length()));
      mvc.perform(postEmpty("/api/v1/deliveries/" + id + "/retry"))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("replay")));
      assertThat(statusOf(id)).isEqualTo(state);
    }
    Endpoint deleted = deletedEndpoint("http://localhost:1/d");
    UUID d1 = delivery(ev, deleted, "DEAD", 3, T0);
    mvc.perform(postEmpty("/api/v1/deliveries/" + d1 + "/retry"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").value("Endpoint deleted"));
    Endpoint disabled = endpoint("http://localhost:1/e", false);
    UUID d2 = delivery(ev, disabled, "DEAD", 3, T0);
    mvc.perform(postEmpty("/api/v1/deliveries/" + d2 + "/retry"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").value("Endpoint disabled — enable it first"));
    mvc.perform(postEmpty("/api/v1/deliveries/" + UUID.randomUUID() + "/retry"))
        .andExpect(status().isNotFound());
    assertThat(auditCount("delivery.retry")).isZero();
  }

  // ---- bulk retry ---------------------------------------------------------------------------

  /** ep1: DEAD a1 (T0), DEAD b1 (T0+1h), FAILED a1; ep2 disabled DEAD; ep3 deleted DEAD. */
  private record Bulk(Endpoint ep1, UUID deadA, UUID deadB, UUID failed, UUID disabledDead) {}

  private Bulk seedBulk() throws Exception {
    Endpoint ep1 = endpoint("http://localhost:1/1", true);
    Endpoint ep2 = endpoint("http://localhost:1/2", false);
    Endpoint ep3 = deletedEndpoint("http://localhost:1/3");
    Event a = event("order.created", T0);
    Event b = event("order.shipped", T0.plus(1, ChronoUnit.HOURS));
    UUID deadA = delivery(a, ep1, "DEAD", 5, T0);
    UUID deadB = delivery(b, ep1, "DEAD", 6, T0.plus(1, ChronoUnit.HOURS));
    UUID failed = delivery(a, ep1, "FAILED", 2, T0.plus(2, ChronoUnit.HOURS));
    UUID disabledDead = delivery(a, ep2, "DEAD", 5, T0);
    delivery(a, ep3, "DEAD", 5, T0);
    delivery(b, ep1, "SUCCEEDED", 1, T0);
    return new Bulk(ep1, deadA, deadB, failed, disabledDead);
  }

  private MvcResult bulk(String body) throws Exception {
    return mvc.perform(admin(postJson("/api/v1/admin/deliveries/retry", body)))
        .andExpect(status().isAccepted())
        .andReturn();
  }

  @Test
  void bulkRetryRequeuesOnlyEnabledMatchingDeliveries() throws Exception {
    Bulk s = seedBulk();
    mvc.perform(admin(postJson("/api/v1/admin/deliveries/retry", "{\"status\":\"DEAD\"}")))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.matched").value(2))
        .andExpect(jsonPath("$.requeued").value(2))
        .andExpect(jsonPath("$.dryRun").value(false));
    assertThat(statusOf(s.deadA())).isEqualTo("PENDING");
    assertThat(statusOf(s.deadB())).isEqualTo("PENDING");
    assertThat(statusOf(s.failed())).isEqualTo("FAILED");
    assertThat(statusOf(s.disabledDead())).isEqualTo("DEAD");
    assertThat(
            jdbc.queryForObject(
                "SELECT attempt_offset FROM deliveries WHERE id = ?", Integer.class, s.deadB()))
        .isEqualTo(6);
    assertThat(auditCount("delivery.bulk_retry")).isEqualTo(1);
  }

  @Test
  void bulkRetryFilters() throws Exception {
    Bulk s = seedBulk();
    bulkExpect("{\"status\":\"FAILED\",\"dryRun\":true}", 1, 0, true);
    bulkExpect("{\"status\":\"DEAD\",\"eventType\":\"order.shipped\",\"dryRun\":true}", 1, 0, true);
    bulkExpect(
        "{\"status\":\"DEAD\",\"endpointId\":\"" + s.ep1().getId() + "\",\"dryRun\":true}",
        2,
        0,
        true);
    bulkExpect(
        "{\"status\":\"DEAD\",\"endpointId\":\"" + UUID.randomUUID() + "\",\"dryRun\":true}",
        0,
        0,
        true);
    // [from, to): only the T0 delivery
    bulkExpect(
        "{\"status\":\"DEAD\",\"createdFrom\":\"2026-03-01T10:00:00Z\","
            + "\"createdTo\":\"2026-03-01T11:00:00Z\",\"dryRun\":true}",
        1,
        0,
        true);
    assertThat(statusOf(s.deadA())).isEqualTo("DEAD");
    assertThat(statusOf(s.failed())).isEqualTo("FAILED");
  }

  @Test
  void bulkRetryLimitTakesTheNewestFirstAndMatchedIgnoresIt() throws Exception {
    Bulk s = seedBulk();
    bulkExpect("{\"status\":\"DEAD\",\"limit\":1}", 2, 1, false);
    assertThat(statusOf(s.deadB())).isEqualTo("PENDING");
    assertThat(statusOf(s.deadA())).isEqualTo("DEAD");
  }

  @Test
  void bulkRetryDryRunChangesNothing() throws Exception {
    Bulk s = seedBulk();
    bulkExpect("{\"status\":\"DEAD\",\"dryRun\":true}", 2, 0, true);
    assertThat(statusOf(s.deadA())).isEqualTo("DEAD");
    assertThat(statusOf(s.deadB())).isEqualTo("DEAD");
  }

  private void bulkExpect(String body, long matched, long requeued, boolean dryRunOrZero)
      throws Exception {
    JsonNode r = json.readTree(bulk(body).getResponse().getContentAsString());
    assertThat(r.get("matched").asLong()).as(body).isEqualTo(matched);
    assertThat(r.get("requeued").asLong()).as(body).isEqualTo(requeued);
  }

  @Test
  void bulkRetryValidationAndAuthorization() throws Exception {
    mvc.perform(admin(postJson("/api/v1/admin/deliveries/retry", "{\"status\":\"SUCCEEDED\"}")))
        .andExpect(status().isBadRequest());
    mvc.perform(admin(postJson("/api/v1/admin/deliveries/retry", "{}")))
        .andExpect(status().isBadRequest());
    mvc.perform(
            admin(postJson("/api/v1/admin/deliveries/retry", "{\"status\":\"DEAD\",\"limit\":0}")))
        .andExpect(status().isBadRequest());
    mvc.perform(
            admin(
                postJson(
                    "/api/v1/admin/deliveries/retry", "{\"status\":\"DEAD\",\"limit\":10001}")))
        .andExpect(status().isBadRequest());
    // the default test customizer sends the normal (non-admin) key
    mvc.perform(postJson("/api/v1/admin/deliveries/retry", "{\"status\":\"DEAD\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.detail").value("Admin API key required"));
  }

  // ---- event replay -------------------------------------------------------------------------

  @Test
  void replayCreatesNewPendingDeliveriesLinkedToTheLatestOne() throws Exception {
    Endpoint withHistory = endpoint("http://localhost:1/a", true, "order.created");
    Endpoint fresh = endpoint("http://localhost:1/b", true, "*");
    Event ev = event("order.created", T0);
    UUID original = delivery(ev, withHistory, "SUCCEEDED", 1, T0);

    MvcResult r =
        mvc.perform(postEmpty("/api/v1/events/" + ev.getId() + "/replay"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.eventId").value(ev.getId().toString()))
            .andExpect(jsonPath("$.deliveries.length()").value(2))
            .andExpect(jsonPath("$.skipped.length()").value(0))
            .andReturn();
    JsonNode body = json.readTree(r.getResponse().getContentAsString());
    for (JsonNode d : body.get("deliveries")) {
      assertThat(d.get("status").asText()).isEqualTo("PENDING");
      UUID endpointId = UUID.fromString(d.get("endpointId").asText());
      if (endpointId.equals(withHistory.getId())) {
        assertThat(d.get("replayOf").asText()).isEqualTo(original.toString());
      } else {
        assertThat(endpointId).isEqualTo(fresh.getId());
        assertThat(d.get("replayOf").isNull()).isTrue();
      }
      assertThat(d.get("id").asText()).isNotEqualTo(original.toString());
    }
    assertThat(statusOf(original)).isEqualTo("SUCCEEDED");
    assertThat(auditCount("event.replay")).isEqualTo(1);

    // replaying again links to the most recent delivery (the previous replay)
    JsonNode second =
        json.readTree(
            mvc.perform(
                    postJson(
                        "/api/v1/events/" + ev.getId() + "/replay",
                        "{\"endpointIds\":[\"" + withHistory.getId() + "\"]}"))
                .andReturn()
                .getResponse()
                .getContentAsString());
    String firstReplayId = null;
    for (JsonNode d : body.get("deliveries")) {
      if (d.get("endpointId").asText().equals(withHistory.getId().toString())) {
        firstReplayId = d.get("id").asText();
      }
    }
    assertThat(second.get("deliveries").get(0).get("replayOf").asText()).isEqualTo(firstReplayId);
  }

  @Test
  void replayReportsEverySkipReason() throws Exception {
    Endpoint ok = endpoint("http://localhost:1/ok", true, "order.created");
    Endpoint disabled = endpoint("http://localhost:1/dis", false, "order.created");
    Endpoint deleted = deletedEndpoint("http://localhost:1/del");
    Endpoint other = endpoint("http://localhost:1/other", true, "invoice.paid");
    UUID unknown = UUID.randomUUID();
    Event ev = event("order.created", T0);

    String ids =
        List.of(ok, disabled, deleted, other).stream()
                .map(e -> "\"" + e.getId() + "\"")
                .collect(java.util.stream.Collectors.joining(","))
            + ",\""
            + unknown
            + "\"";
    JsonNode body =
        json.readTree(
            mvc.perform(
                    postJson(
                        "/api/v1/events/" + ev.getId() + "/replay",
                        "{\"endpointIds\":[" + ids + "]}"))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString());
    assertThat(body.get("deliveries")).hasSize(1);
    assertThat(body.get("deliveries").get(0).get("endpointId").asText())
        .isEqualTo(ok.getId().toString());
    Map<String, String> reasons = new java.util.HashMap<>();
    body.get("skipped")
        .forEach(s -> reasons.put(s.get("endpointId").asText(), s.get("reason").asText()));
    assertThat(reasons)
        .containsEntry(disabled.getId().toString(), "disabled")
        .containsEntry(deleted.getId().toString(), "deleted")
        .containsEntry(other.getId().toString(), "not_subscribed")
        .containsEntry(unknown.toString(), "not_found")
        .hasSize(4);
  }

  @Test
  void replayOfUnknownEventIs404() throws Exception {
    mvc.perform(postEmpty("/api/v1/events/" + UUID.randomUUID() + "/replay"))
        .andExpect(status().isNotFound());
  }

  @Test
  void duplicateOriginalDeliveryIsStillRejected() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/x", true);
    Event ev = event("a.b", T0);
    delivery(ev, ep, "SUCCEEDED", 1, T0);
    assertThatThrownBy(
            () ->
                jdbc.update(
                    "INSERT INTO deliveries (id, event_id, endpoint_id, status, attempt_count,"
                        + " created_at, updated_at, version) VALUES (?, ?, ?, 'PENDING', 0, now(),"
                        + " now(), 0)",
                    UUID.randomUUID(),
                    ev.getId(),
                    ep.getId()))
        .isInstanceOf(DataIntegrityViolationException.class);
    // a replay row (replay_of set) is allowed
    UUID original =
        jdbc.queryForObject("SELECT id FROM deliveries WHERE event_id = ?", UUID.class, ev.getId());
    jdbc.update(
        "INSERT INTO deliveries (id, event_id, endpoint_id, status, attempt_count, created_at,"
            + " updated_at, version, replay_of) VALUES (?, ?, ?, 'PENDING', 0, now(), now(), 0, ?)",
        UUID.randomUUID(),
        ev.getId(),
        ep.getId(),
        original);
  }

  // ---- endpoint recovery --------------------------------------------------------------------

  private record Recover(Endpoint ep, UUID deadDelivery, Event dead, Event ok, Event none) {}

  private Recover seedRecover() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/r", true, "order.created");
    Event dead = event("order.created", T0.plusSeconds(60));
    Event ok = event("order.created", T0.plusSeconds(120));
    Event none = event("order.created", T0.plusSeconds(180));
    Event otherType = event("invoice.paid", T0.plusSeconds(240));
    Event outside = event("order.created", T0.plus(5, ChronoUnit.HOURS));
    UUID deadDelivery = delivery(dead, ep, "DEAD", 5, T0.plusSeconds(61));
    delivery(ok, ep, "SUCCEEDED", 1, T0.plusSeconds(121));
    assertThat(otherType).isNotNull();
    assertThat(outside).isNotNull();
    return new Recover(ep, deadDelivery, dead, ok, none);
  }

  private static final String WINDOW =
      "\"from\":\"2026-03-01T10:00:00Z\",\"to\":\"2026-03-01T11:00:00Z\"";

  private JsonNode recover(Endpoint ep, String body) throws Exception {
    return json.readTree(
        mvc.perform(admin(postJson("/api/v1/admin/endpoints/" + ep.getId() + "/recover", body)))
            .andExpect(status().isAccepted())
            .andReturn()
            .getResponse()
            .getContentAsString());
  }

  @Test
  void recoverOnlyFailedUsesLatestDeadOrMissingDeliveries() throws Exception {
    Recover s = seedRecover();
    JsonNode dry = recover(s.ep(), "{" + WINDOW + ",\"dryRun\":true}");
    assertThat(dry.get("matched").asInt()).isEqualTo(2);
    assertThat(dry.get("created").asInt()).isZero();
    assertThat(dry.get("dryRun").asBoolean()).isTrue();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM deliveries", Integer.class)).isEqualTo(2);

    JsonNode real = recover(s.ep(), "{" + WINDOW + "}");
    assertThat(real.get("matched").asInt()).isEqualTo(2);
    assertThat(real.get("created").asInt()).isEqualTo(2);
    List<Map<String, Object>> created =
        jdbc.queryForList(
            "SELECT event_id, replay_of, status FROM deliveries WHERE replay_of IS NOT NULL"
                + " OR event_id = ? AND status = 'PENDING'",
            s.none().getId());
    assertThat(created).hasSize(2);
    for (Map<String, Object> row : created) {
      assertThat(row.get("status")).isEqualTo("PENDING");
      if (row.get("event_id").equals(s.dead().getId())) {
        assertThat(row.get("replay_of")).isEqualTo(s.deadDelivery());
      } else {
        assertThat(row.get("event_id")).isEqualTo(s.none().getId());
        assertThat(row.get("replay_of")).isNull();
      }
    }
    assertThat(auditCount("endpoint.recover")).isEqualTo(2);
  }

  @Test
  void recoverWithOnlyFailedFalseMatchesEveryEventOfASubscribedType() throws Exception {
    Recover s = seedRecover();
    JsonNode r = recover(s.ep(), "{" + WINDOW + ",\"onlyFailed\":false,\"limit\":2}");
    assertThat(r.get("matched").asInt()).isEqualTo(3);
    assertThat(r.get("created").asInt()).isEqualTo(2);
    // oldest first: dead and ok were replayed, none was left
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM deliveries WHERE replay_of IS NOT NULL", Integer.class))
        .isEqualTo(2);
  }

  @Test
  void recoverRespectsWildcardSubscriptions() throws Exception {
    Endpoint star = endpoint("http://localhost:1/star", true, "*");
    event("anything.goes", T0.plusSeconds(10));
    JsonNode r = recover(star, "{" + WINDOW + "}");
    assertThat(r.get("matched").asInt()).isEqualTo(1);
    assertThat(r.get("created").asInt()).isEqualTo(1);
  }

  @Test
  void recoverValidationStatusCodesAndAuthorization() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/r", true);
    String path = "/api/v1/admin/endpoints/" + ep.getId() + "/recover";
    mvc.perform(
            admin(
                postJson(
                    path, "{\"from\":\"2026-03-01T11:00:00Z\",\"to\":\"2026-03-01T10:00:00Z\"}")))
        .andExpect(status().isBadRequest());
    mvc.perform(admin(postJson(path, "{\"from\":\"2026-03-01T10:00:00Z\"}")))
        .andExpect(status().isBadRequest());
    mvc.perform(admin(postJson(path, "{" + WINDOW + ",\"limit\":0}")))
        .andExpect(status().isBadRequest());
    mvc.perform(
            admin(
                postJson(
                    "/api/v1/admin/endpoints/" + UUID.randomUUID() + "/recover",
                    "{" + WINDOW + "}")))
        .andExpect(status().isNotFound());
    Endpoint deleted = deletedEndpoint("http://localhost:1/d");
    mvc.perform(
            admin(
                postJson(
                    "/api/v1/admin/endpoints/" + deleted.getId() + "/recover", "{" + WINDOW + "}")))
        .andExpect(status().isNotFound());
    Endpoint disabled = endpoint("http://localhost:1/dis", false);
    mvc.perform(
            admin(
                postJson(
                    "/api/v1/admin/endpoints/" + disabled.getId() + "/recover",
                    "{" + WINDOW + "}")))
        .andExpect(status().isConflict());
    mvc.perform(postJson(path, "{" + WINDOW + "}")).andExpect(status().isForbidden());
  }

  // ---- audit --------------------------------------------------------------------------------

  private static String plainKeyActor() {
    return ApiKeys.fingerprintName(TestAuthConfiguration.API_KEY);
  }

  private Map<String, Object> onlyAuditRow(String action) {
    List<Map<String, Object>> rows =
        jdbc.queryForList("SELECT * FROM audit_log WHERE action = ?", action);
    assertThat(rows).as(action).hasSize(1);
    return rows.get(0);
  }

  @Test
  void endpointLifecycleIsAuditedWithoutSecretsOrUrls() throws Exception {
    String url = "https://hooks.example.com/very/secret/path?token=abc123";
    MvcResult created =
        mvc.perform(
                postJson(
                        "/api/v1/endpoints",
                        "{\"url\":\"" + url + "\",\"eventTypes\":[\"order.created\"]}")
                    .header("X-Request-Id", "req-audit-1"))
            .andExpect(status().isCreated())
            .andReturn();
    JsonNode c = json.readTree(created.getResponse().getContentAsString());
    UUID id = UUID.fromString(c.get("id").asText());
    String createSecret = c.get("secret").asText();

    Map<String, Object> row = onlyAuditRow("endpoint.create");
    assertThat(row.get("actor")).isEqualTo(plainKeyActor());
    assertThat(row.get("target_type")).isEqualTo("endpoint");
    assertThat(row.get("target_id")).isEqualTo(id);
    assertThat(row.get("request_id")).isEqualTo("req-audit-1");

    String newUrl = "https://other.example.com/rotated/endpoint";
    mvc.perform(
            patch("/api/v1/endpoints/" + id)
                .contentType("application/json")
                .content("{\"url\":\"" + newUrl + "\",\"description\":\"d\"}"))
        .andExpect(status().isOk());
    Map<String, Object> update = onlyAuditRow("endpoint.update");
    String updateDetails = update.get("details").toString();
    assertThat(updateDetails).contains("urlChanged").contains("url").contains("description");
    assertThat(updateDetails).doesNotContain("example.com").doesNotContain("token");

    MvcResult rotated =
        mvc.perform(postJson("/api/v1/endpoints/" + id + "/secret/rotate", "{\"graceSeconds\":60}"))
            .andExpect(status().isOk())
            .andReturn();
    String newSecret =
        json.readTree(rotated.getResponse().getContentAsString()).get("secret").asText();
    Map<String, Object> rotate = onlyAuditRow("endpoint.secret_rotate");
    assertThat(rotate.get("target_id")).isEqualTo(id);
    assertThat(rotate.get("details").toString())
        .doesNotContain(newSecret)
        .doesNotContain(createSecret)
        .doesNotContain("whsec");

    mvc.perform(delete("/api/v1/endpoints/" + id)).andExpect(status().isNoContent());
    assertThat(onlyAuditRow("endpoint.delete").get("target_id")).isEqualTo(id);

    // no audit row anywhere contains the url, a secret or a payload
    String all =
        jdbc.queryForList("SELECT details::text AS d FROM audit_log").stream()
            .map(m -> m.get("d").toString())
            .reduce("", String::concat);
    assertThat(all)
        .doesNotContain("hooks.example.com")
        .doesNotContain(newSecret)
        .doesNotContain("secret-payload");
  }

  @Test
  void replayRetryBulkAndRecoverAreAuditedWithTheCallingKey() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/x", true, "order.created");
    Event ev = event("order.created", T0);
    UUID dead = delivery(ev, ep, "DEAD", 3, T0);

    mvc.perform(
            postEmpty("/api/v1/deliveries/" + dead + "/retry").header("X-Request-Id", "req-retry"))
        .andExpect(status().isAccepted());
    Map<String, Object> retry = onlyAuditRow("delivery.retry");
    assertThat(retry.get("actor")).isEqualTo(plainKeyActor());
    assertThat(retry.get("target_type")).isEqualTo("delivery");
    assertThat(retry.get("target_id")).isEqualTo(dead);
    assertThat(retry.get("request_id")).isEqualTo("req-retry");

    mvc.perform(postEmpty("/api/v1/events/" + ev.getId() + "/replay"))
        .andExpect(status().isAccepted());
    Map<String, Object> replay = onlyAuditRow("event.replay");
    assertThat(replay.get("target_type")).isEqualTo("event");
    assertThat(replay.get("target_id")).isEqualTo(ev.getId());

    mvc.perform(admin(postJson("/api/v1/admin/deliveries/retry", "{\"status\":\"DEAD\"}")))
        .andExpect(status().isAccepted());
    Map<String, Object> bulk = onlyAuditRow("delivery.bulk_retry");
    assertThat(bulk.get("actor")).isEqualTo("admin");
    assertThat(bulk.get("target_type")).isEqualTo("delivery");
    assertThat(bulk.get("target_id")).isNull();

    mvc.perform(
            admin(
                postJson("/api/v1/admin/endpoints/" + ep.getId() + "/recover", "{" + WINDOW + "}")))
        .andExpect(status().isAccepted());
    Map<String, Object> recover = onlyAuditRow("endpoint.recover");
    assertThat(recover.get("actor")).isEqualTo("admin");
    assertThat(recover.get("target_type")).isEqualTo("endpoint");
    assertThat(recover.get("target_id")).isEqualTo(ep.getId());
    assertThat(recover.get("request_id")).isNotNull();
  }

  @Test
  void rolledBackChangeLeavesNoAuditRow() {
    assertThatThrownBy(
            () ->
                tx.executeWithoutResult(
                    s -> {
                      auditService.record(
                          AuditService.ENDPOINT_DELETE, "endpoint", UUID.randomUUID(), Map.of());
                      throw new IllegalStateException("boom");
                    }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(auditCount("endpoint.delete")).isZero();
  }

  @Test
  void failedOperationsWriteNoAuditRow() throws Exception {
    mvc.perform(delete("/api/v1/endpoints/" + UUID.randomUUID())).andExpect(status().isNotFound());
    mvc.perform(postJson("/api/v1/endpoints/" + UUID.randomUUID() + "/secret/rotate", "{}"))
        .andExpect(status().isNotFound());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
  }

  @Test
  void auditLogEndpointFiltersAndIsAdminOnly() throws Exception {
    Endpoint ep = endpoint("http://localhost:1/x", true, "order.created");
    Event ev = event("order.created", T0);
    UUID dead = delivery(ev, ep, "DEAD", 3, T0);
    mvc.perform(postEmpty("/api/v1/deliveries/" + dead + "/retry"))
        .andExpect(status().isAccepted());
    mvc.perform(postEmpty("/api/v1/events/" + ev.getId() + "/replay"))
        .andExpect(status().isAccepted());

    mvc.perform(get("/api/v1/admin/audit")).andExpect(status().isForbidden());
    mvc.perform(admin(get("/api/v1/admin/audit")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalElements").value(2))
        .andExpect(jsonPath("$.content[0].action").value("event.replay"))
        .andExpect(jsonPath("$.content[1].action").value("delivery.retry"))
        .andExpect(jsonPath("$.content[1].targetId").value(dead.toString()))
        .andExpect(jsonPath("$.content[1].actor").value(plainKeyActor()));
    mvc.perform(admin(get("/api/v1/admin/audit?action=delivery.retry")))
        .andExpect(jsonPath("$.totalElements").value(1));
    mvc.perform(admin(get("/api/v1/admin/audit?targetType=event&targetId=" + ev.getId())))
        .andExpect(jsonPath("$.totalElements").value(1));
    mvc.perform(admin(get("/api/v1/admin/audit?actor=nobody")))
        .andExpect(jsonPath("$.totalElements").value(0));
  }

  @Test
  void adminOperationsCounterIsExposedPerAction() throws Exception {
    double before = counter("delivery.bulk_retry");
    mvc.perform(admin(postJson("/api/v1/admin/deliveries/retry", "{\"status\":\"DEAD\"}")))
        .andExpect(status().isAccepted());
    assertThat(counter("delivery.bulk_retry")).isEqualTo(before + 1);
  }

  private double counter(String action) {
    return meters.get("hookrelay.admin.operations").tag("action", action).counter().count();
  }

  @SuppressWarnings("unused")
  private static String bearer() {
    return HttpHeaders.AUTHORIZATION;
  }
}
