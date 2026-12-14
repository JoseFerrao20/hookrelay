package io.github.joseferrao20.hookrelay.admin;

import io.github.joseferrao20.hookrelay.audit.AuditService;
import io.github.joseferrao20.hookrelay.common.ConflictException;
import io.github.joseferrao20.hookrelay.common.FieldValidationException;
import io.github.joseferrao20.hookrelay.common.NotFoundException;
import io.github.joseferrao20.hookrelay.delivery.Delivery;
import io.github.joseferrao20.hookrelay.delivery.DeliveryRepository;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.endpoint.EndpointRepository;
import io.github.joseferrao20.hookrelay.event.Event;
import io.github.joseferrao20.hookrelay.event.EventRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Event replay (new deliveries for an event) and endpoint recovery (replay of a time range). */
@Service
public class ReplayService {

  private final EventRepository events;
  private final EndpointRepository endpoints;
  private final DeliveryRepository deliveries;
  private final NamedParameterJdbcTemplate jdbc;
  private final AuditService audit;
  private final Clock clock;

  public ReplayService(
      EventRepository events,
      EndpointRepository endpoints,
      DeliveryRepository deliveries,
      NamedParameterJdbcTemplate jdbc,
      AuditService audit,
      Clock clock) {
    this.events = events;
    this.endpoints = endpoints;
    this.deliveries = deliveries;
    this.jdbc = jdbc;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional
  public ReplayResponse replay(UUID eventId, List<UUID> requested) {
    Event event =
        events
            .findById(eventId)
            .orElseThrow(() -> new NotFoundException("Event " + eventId + " not found"));
    List<Endpoint> subscribers = endpoints.findSubscribers(event.getEventType());
    List<ReplayResponse.Skipped> skipped = new ArrayList<>();
    List<UUID> targets = new ArrayList<>();
    if (requested == null || requested.isEmpty()) {
      subscribers.forEach(e -> targets.add(e.getId()));
    } else {
      Set<UUID> subscriberIds =
          subscribers.stream().map(Endpoint::getId).collect(Collectors.toSet());
      for (UUID id : new LinkedHashSet<>(requested)) {
        Endpoint endpoint = endpoints.findById(id).orElse(null);
        if (endpoint == null) {
          skipped.add(new ReplayResponse.Skipped(id, "not_found"));
        } else if (endpoint.getDeletedAt() != null) {
          skipped.add(new ReplayResponse.Skipped(id, "deleted"));
        } else if (!endpoint.isEnabled()) {
          skipped.add(new ReplayResponse.Skipped(id, "disabled"));
        } else if (!subscriberIds.contains(id)) {
          skipped.add(new ReplayResponse.Skipped(id, "not_subscribed"));
        } else {
          targets.add(id);
        }
      }
    }
    Instant now = clock.instant();
    List<Delivery> created = new ArrayList<>();
    for (UUID endpointId : targets) {
      UUID replayOf =
          deliveries
              .findFirstByEventIdAndEndpointIdOrderByCreatedAtDescIdDesc(eventId, endpointId)
              .map(Delivery::getId)
              .orElse(null);
      created.add(new Delivery(eventId, endpointId, replayOf, now));
    }
    deliveries.saveAll(created);
    audit.record(
        AuditService.EVENT_REPLAY,
        "event",
        eventId,
        AuditService.details(
            "endpointIds", requested == null || requested.isEmpty() ? null : requested,
            "created", created.size(),
            "skipped", skipped.size()));
    return new ReplayResponse(
        eventId,
        created.stream()
            .map(
                d ->
                    new ReplayResponse.Created(
                        d.getId(), d.getEndpointId(), d.getStatus().name(), d.getReplayOf()))
            .toList(),
        skipped);
  }

  /**
   * Creates replay deliveries for the events in {@code [from, to)} that the endpoint subscribes to,
   * oldest first, in one INSERT ... SELECT.
   */
  @Transactional
  public RecoverResponse recover(UUID endpointId, RecoverRequest request) {
    if (!request.to().isAfter(request.from())) {
      throw new FieldValidationException("to", "must be after from");
    }
    Endpoint endpoint =
        endpoints
            .findByIdAndDeletedAtIsNull(endpointId)
            .orElseThrow(() -> new NotFoundException("Endpoint " + endpointId + " not found"));
    if (!endpoint.isEnabled()) {
      throw new ConflictException("Endpoint disabled — enable it first");
    }
    Instant now = clock.instant();
    MapSqlParameterSource params =
        new MapSqlParameterSource()
            .addValue("endpointId", endpointId)
            .addValue("from", utc(request.from()))
            .addValue("to", utc(request.to()))
            .addValue("onlyFailed", request.onlyFailedOrDefault())
            .addValue("now", utc(now))
            .addValue("limit", request.limitOrDefault());
    String from =
        """
        FROM events ev
        LEFT JOIN LATERAL (
            SELECT d.id, d.status FROM deliveries d
             WHERE d.event_id = ev.id AND d.endpoint_id = :endpointId
             ORDER BY d.created_at DESC, d.id DESC LIMIT 1) latest ON TRUE
        WHERE ev.created_at >= :from AND ev.created_at < :to
          AND EXISTS (SELECT 1 FROM endpoint_event_types t
                       WHERE t.endpoint_id = :endpointId
                         AND (t.event_type = ev.event_type OR t.event_type = '*'))
          AND (NOT :onlyFailed OR latest.id IS NULL OR latest.status = 'DEAD')
        """;
    Long matched = jdbc.queryForObject("SELECT count(*) " + from, params, Long.class);
    long created = 0;
    if (!request.isDryRun()) {
      created =
          jdbc.update(
              """
              INSERT INTO deliveries (id, event_id, endpoint_id, status, attempt_count,
                                      next_attempt_at, created_at, updated_at, version,
                                      replay_of, attempt_offset)
              SELECT gen_random_uuid(), ev.id, :endpointId, 'PENDING', 0, :now, :now, :now, 0,
                     latest.id, 0
              """
                  + from
                  + " ORDER BY ev.created_at, ev.id LIMIT :limit",
              params);
    }
    audit.record(
        AuditService.ENDPOINT_RECOVER,
        "endpoint",
        endpointId,
        AuditService.details(
            "from", request.from().toString(),
            "to", request.to().toString(),
            "onlyFailed", request.onlyFailedOrDefault(),
            "limit", request.limitOrDefault(),
            "dryRun", request.isDryRun(),
            "matched", matched,
            "created", created));
    return new RecoverResponse(matched == null ? 0 : matched, created, request.isDryRun());
  }

  static OffsetDateTime utc(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }
}
