package io.github.joseferrao20.hookrelay.admin;

import io.github.joseferrao20.hookrelay.audit.AuditService;
import io.github.joseferrao20.hookrelay.common.FieldValidationException;
import io.github.joseferrao20.hookrelay.delivery.DeliveryStatus;
import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Requeues DEAD or FAILED deliveries matching a filter, in one UPDATE statement. */
@Service
public class BulkRetryService {

  private final NamedParameterJdbcTemplate jdbc;
  private final AuditService audit;
  private final Clock clock;

  public BulkRetryService(NamedParameterJdbcTemplate jdbc, AuditService audit, Clock clock) {
    this.jdbc = jdbc;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional
  public BulkRetryResponse retry(BulkRetryRequest request) {
    if (request.status() != DeliveryStatus.DEAD && request.status() != DeliveryStatus.FAILED) {
      throw new FieldValidationException("status", "must be DEAD or FAILED");
    }
    Instant now = clock.instant();
    MapSqlParameterSource params =
        new MapSqlParameterSource()
            .addValue("status", request.status().name())
            .addValue("now", ReplayService.utc(now))
            .addValue("limit", request.limitOrDefault());
    StringBuilder where =
        new StringBuilder(
            "d.status = :status AND e.enabled AND e.deleted_at IS NULL"
                + " AND (d.locked_until IS NULL OR d.locked_until < :now)");
    if (request.endpointId() != null) {
      where.append(" AND d.endpoint_id = :endpointId");
      params.addValue("endpointId", request.endpointId());
    }
    if (request.eventType() != null) {
      where.append(" AND ev.event_type = :eventType");
      params.addValue("eventType", request.eventType());
    }
    if (request.createdFrom() != null) {
      where.append(" AND d.created_at >= :createdFrom");
      params.addValue("createdFrom", ReplayService.utc(request.createdFrom()));
    }
    if (request.createdTo() != null) {
      where.append(" AND d.created_at < :createdTo");
      params.addValue("createdTo", ReplayService.utc(request.createdTo()));
    }
    String from =
        " FROM deliveries d JOIN endpoints e ON e.id = d.endpoint_id"
            + " JOIN events ev ON ev.id = d.event_id WHERE "
            + where;
    Long matched = jdbc.queryForObject("SELECT count(*)" + from, params, Long.class);
    long requeued = 0;
    if (!request.isDryRun()) {
      requeued =
          jdbc.update(
              """
              UPDATE deliveries SET status = 'PENDING', next_attempt_at = :now,
                     locked_until = NULL, attempt_offset = attempt_count,
                     version = version + 1, updated_at = :now
               WHERE id IN (SELECT d.id"""
                  + from
                  + " ORDER BY d.created_at DESC, d.id DESC LIMIT :limit)",
              params);
    }
    audit.record(
        AuditService.DELIVERY_BULK_RETRY,
        "delivery",
        null,
        AuditService.details(
            "status",
            request.status().name(),
            "endpointId",
            request.endpointId() == null ? null : request.endpointId().toString(),
            "eventType",
            request.eventType(),
            "createdFrom",
            request.createdFrom() == null ? null : request.createdFrom().toString(),
            "createdTo",
            request.createdTo() == null ? null : request.createdTo().toString(),
            "limit",
            request.limitOrDefault(),
            "dryRun",
            request.isDryRun(),
            "matched",
            matched,
            "requeued",
            requeued));
    return new BulkRetryResponse(matched == null ? 0 : matched, requeued, request.isDryRun());
  }
}
