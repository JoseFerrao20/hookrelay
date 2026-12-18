package io.github.joseferrao20.hookrelay.audit;

import io.github.joseferrao20.hookrelay.common.PageResponse;
import io.github.joseferrao20.hookrelay.observability.HookrelayMetrics;
import io.github.joseferrao20.hookrelay.observability.RequestIdFilter;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Writes audit rows. {@link #record} joins the caller's transaction, so a rolled-back change leaves
 * no row. Details must never hold secrets, keys, payloads or full URLs.
 */
@Service
public class AuditService {

  public static final String ENDPOINT_CREATE = "endpoint.create";
  public static final String ENDPOINT_UPDATE = "endpoint.update";
  public static final String ENDPOINT_DELETE = "endpoint.delete";
  public static final String ENDPOINT_SECRET_ROTATE = "endpoint.secret_rotate";
  public static final String DELIVERY_RETRY = "delivery.retry";
  public static final String DELIVERY_BULK_RETRY = "delivery.bulk_retry";
  public static final String EVENT_REPLAY = "event.replay";
  public static final String ENDPOINT_RECOVER = "endpoint.recover";
  public static final String DLQ_REDRIVE = "dlq.redrive";
  public static final String DLQ_PURGE = "dlq.purge";
  public static final String ENCRYPTION_REENCRYPT = "encryption.reencrypt";
  public static final String API_KEY_CREATE = "api_key.create";
  public static final String API_KEY_REVOKE = "api_key.revoke";

  private static final String SYSTEM_ACTOR = "system";

  private final AuditRepository repository;
  private final Clock clock;
  private final HookrelayMetrics metrics;

  public AuditService(AuditRepository repository, Clock clock, HookrelayMetrics metrics) {
    this.repository = repository;
    this.clock = clock;
    this.metrics = metrics;
  }

  /** Builds an ordered details map from alternating key/value arguments, skipping null values. */
  public static Map<String, Object> details(Object... keyValues) {
    Map<String, Object> map = new LinkedHashMap<>();
    for (int i = 0; i + 1 < keyValues.length; i += 2) {
      if (keyValues[i + 1] != null) {
        map.put((String) keyValues[i], keyValues[i + 1]);
      }
    }
    return map;
  }

  @Transactional
  public void record(String action, String targetType, UUID targetId, Map<String, Object> details) {
    repository.save(
        new AuditEntry(
            clock.instant(),
            actor(),
            action,
            targetType,
            targetId,
            MDC.get(RequestIdFilter.MDC_KEY),
            details == null ? Map.of() : details));
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              metrics.adminOperation(action);
            }
          });
    } else {
      metrics.adminOperation(action);
    }
  }

  @Transactional(readOnly = true)
  public PageResponse<AuditEntryResponse> list(
      String action, String targetType, UUID targetId, String actor, int page, int size) {
    Specification<AuditEntry> spec = (root, query, cb) -> cb.conjunction();
    if (action != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("action"), action));
    }
    if (targetType != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("targetType"), targetType));
    }
    if (targetId != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("targetId"), targetId));
    }
    if (actor != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("actor"), actor));
    }
    return PageResponse.of(
        repository.findAll(
            spec,
            PageRequest.of(
                page, size, Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("id")))),
        AuditEntryResponse::from);
  }

  private static String actor() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.isAuthenticated() && auth.getName() != null
        ? auth.getName()
        : SYSTEM_ACTOR;
  }
}
