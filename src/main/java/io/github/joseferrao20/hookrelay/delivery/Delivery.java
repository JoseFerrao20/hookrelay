package io.github.joseferrao20.hookrelay.delivery;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "deliveries")
public class Delivery {

  @Id private UUID id;

  @Column(name = "event_id", nullable = false)
  private UUID eventId;

  @Column(name = "endpoint_id", nullable = false)
  private UUID endpointId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private DeliveryStatus status;

  @Column(name = "attempt_count", nullable = false)
  private int attemptCount;

  @Column(name = "next_attempt_at")
  private Instant nextAttemptAt;

  @Column(name = "last_attempt_at")
  private Instant lastAttemptAt;

  @Column(name = "last_response_status")
  private Integer lastResponseStatus;

  @Column(name = "last_error", length = 2000)
  private String lastError;

  @Column(name = "locked_until")
  private Instant lockedUntil;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "replay_of")
  private UUID replayOf;

  @Column(name = "attempt_offset", nullable = false)
  private int attemptOffset;

  @Version
  @Column(nullable = false)
  private long version;

  protected Delivery() {}

  public Delivery(UUID eventId, UUID endpointId, Instant now) {
    this.id = UUID.randomUUID();
    this.eventId = eventId;
    this.endpointId = endpointId;
    this.status = DeliveryStatus.PENDING;
    this.attemptCount = 0;
    this.nextAttemptAt = now;
    this.createdAt = now;
    this.updatedAt = now;
  }

  /** A replay: a new delivery of an already known event; {@code replayOf} may be null. */
  public Delivery(UUID eventId, UUID endpointId, UUID replayOf, Instant now) {
    this(eventId, endpointId, now);
    this.replayOf = replayOf;
  }

  public UUID getId() {
    return id;
  }

  public UUID getEventId() {
    return eventId;
  }

  public UUID getEndpointId() {
    return endpointId;
  }

  public DeliveryStatus getStatus() {
    return status;
  }

  public int getAttemptCount() {
    return attemptCount;
  }

  public Instant getNextAttemptAt() {
    return nextAttemptAt;
  }

  public Instant getLastAttemptAt() {
    return lastAttemptAt;
  }

  public Integer getLastResponseStatus() {
    return lastResponseStatus;
  }

  public String getLastError() {
    return lastError;
  }

  public Instant getLockedUntil() {
    return lockedUntil;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public UUID getReplayOf() {
    return replayOf;
  }

  public int getAttemptOffset() {
    return attemptOffset;
  }

  public long getVersion() {
    return version;
  }
}
