package io.github.joseferrao20.hookrelay.delivery;

import io.github.joseferrao20.hookrelay.audit.AuditService;
import io.github.joseferrao20.hookrelay.common.ConflictException;
import io.github.joseferrao20.hookrelay.common.NotFoundException;
import io.github.joseferrao20.hookrelay.common.PageResponse;
import io.github.joseferrao20.hookrelay.common.Pagination;
import io.github.joseferrao20.hookrelay.endpoint.Endpoint;
import io.github.joseferrao20.hookrelay.endpoint.EndpointRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeliveryService {

  private final DeliveryRepository repository;
  private final DeliveryAttemptRepository attempts;
  private final EndpointRepository endpoints;
  private final AuditService audit;
  private final Clock clock;

  public DeliveryService(
      DeliveryRepository repository,
      DeliveryAttemptRepository attempts,
      EndpointRepository endpoints,
      AuditService audit,
      Clock clock) {
    this.repository = repository;
    this.attempts = attempts;
    this.endpoints = endpoints;
    this.audit = audit;
    this.clock = clock;
  }

  /**
   * Requeues a DEAD or FAILED delivery under the same id with a fresh retry budget: {@code
   * attempt_offset = attempt_count}, version bumped (drops any in-flight message).
   */
  @Transactional
  public DeliveryResponse retry(UUID id) {
    Delivery delivery =
        repository
            .findById(id)
            .orElseThrow(() -> new NotFoundException("Delivery " + id + " not found"));
    if (delivery.getStatus() != DeliveryStatus.DEAD
        && delivery.getStatus() != DeliveryStatus.FAILED) {
      throw new ConflictException(
          "Delivery is "
              + delivery.getStatus()
              + "; only DEAD or FAILED deliveries can be retried. "
              + "Use the event replay to send it again.");
    }
    Endpoint endpoint = endpoints.findById(delivery.getEndpointId()).orElseThrow();
    if (endpoint.getDeletedAt() != null) {
      throw new ConflictException("Endpoint deleted");
    }
    if (!endpoint.isEnabled()) {
      throw new ConflictException("Endpoint disabled \u2014 enable it first");
    }
    DeliveryStatus previous = delivery.getStatus();
    int attemptCount = delivery.getAttemptCount();
    Instant now = clock.instant();
    if (delivery.getLockedUntil() != null && delivery.getLockedUntil().isAfter(now)) {
      throw new ConflictException(
          "An attempt for this delivery is in progress; retry after it finishes");
    }
    if (repository.requeue(id, now) == 0) {
      throw new ConflictException("Delivery changed state concurrently; try again");
    }
    audit.record(
        AuditService.DELIVERY_RETRY,
        "delivery",
        id,
        AuditService.details("previousStatus", previous.name(), "attemptOffset", attemptCount));
    return DeliveryResponse.from(repository.findById(id).orElseThrow());
  }

  @Transactional(readOnly = true)
  public PageResponse<DeliveryResponse> list(
      UUID eventId, UUID endpointId, DeliveryStatus status, int page, int size) {
    Specification<Delivery> spec = (root, query, cb) -> cb.conjunction();
    if (eventId != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("eventId"), eventId));
    }
    if (endpointId != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("endpointId"), endpointId));
    }
    if (status != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), status));
    }
    return PageResponse.of(
        repository.findAll(spec, Pagination.newestFirst(page, size)), DeliveryResponse::from);
  }

  @Transactional(readOnly = true)
  public DeliveryResponse get(UUID id) {
    return repository
        .findById(id)
        .map(DeliveryResponse::from)
        .orElseThrow(() -> new NotFoundException("Delivery " + id + " not found"));
  }

  @Transactional(readOnly = true)
  public List<DeliveryAttemptResponse> attempts(UUID id) {
    if (!repository.existsById(id)) {
      throw new NotFoundException("Delivery " + id + " not found");
    }
    return attempts.findByDeliveryIdOrderByAttemptNumberAsc(id).stream()
        .map(DeliveryAttemptResponse::from)
        .toList();
  }
}
