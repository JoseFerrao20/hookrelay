package io.github.joseferrao20.hookrelay.delivery;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DeliveryRepository
    extends JpaRepository<Delivery, UUID>, JpaSpecificationExecutor<Delivery> {

  List<Delivery> findByEventIdOrderByCreatedAtAscIdAsc(UUID eventId);

  /** The most recent delivery of an event to an endpoint, original or replay. */
  Optional<Delivery> findFirstByEventIdAndEndpointIdOrderByCreatedAtDescIdDesc(
      UUID eventId, UUID endpointId);

  /**
   * Puts a DEAD or FAILED delivery back to PENDING with a fresh retry budget. The version bump
   * invalidates any in-flight message. Returns the rows updated (0 when the status changed).
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      value =
          """
          UPDATE deliveries SET status = 'PENDING', next_attempt_at = :now, locked_until = NULL,
                 attempt_offset = attempt_count, version = version + 1, updated_at = :now
           WHERE id = :id AND status IN ('DEAD', 'FAILED')
             AND (locked_until IS NULL OR locked_until < :now)
          """,
      nativeQuery = true)
  int requeue(@Param("id") UUID id, @Param("now") Instant now);

  /**
   * Leases up to {@code limit} due deliveries, at most {@code perEndpoint} per endpoint, in one
   * statement. PostgreSQL rejects FOR UPDATE together with window functions, so the inner query
   * ranks the due rows per endpoint without locking and the middle query re-checks the due
   * conditions while locking them (SKIP LOCKED). Returns rows of {@code [id, newVersion]}.
   */
  @Query(
      value =
          """
          UPDATE deliveries SET locked_until = :lockedUntil, version = version + 1,
                 updated_at = :now
           WHERE id IN (
                 SELECT id FROM deliveries
                  WHERE id IN (
                        SELECT id FROM (
                              SELECT id, next_attempt_at,
                                     ROW_NUMBER() OVER (
                                         PARTITION BY endpoint_id ORDER BY next_attempt_at) AS rn
                                FROM deliveries
                               WHERE status IN ('PENDING', 'FAILED') AND next_attempt_at <= :now
                                 AND (locked_until IS NULL OR locked_until < :now)) ranked
                         WHERE rn <= :perEndpoint
                         ORDER BY next_attempt_at
                         LIMIT :limit)
                    AND status IN ('PENDING', 'FAILED') AND next_attempt_at <= :now
                    AND (locked_until IS NULL OR locked_until < :now)
                    FOR UPDATE SKIP LOCKED)
          RETURNING id, version
          """,
      nativeQuery = true)
  List<Object[]> leaseDue(
      @Param("now") Instant now,
      @Param("lockedUntil") Instant lockedUntil,
      @Param("limit") int limit,
      @Param("perEndpoint") int perEndpoint);

  /** Claims a delivery for one attempt. Returns {@code [attemptCount, newVersion]} or empty. */
  @Query(
      value =
          """
          UPDATE deliveries SET locked_until = :lockedUntil, attempt_count = attempt_count + 1,
                 version = version + 1, updated_at = :now
           WHERE id = :id AND version = :version AND status IN ('PENDING', 'FAILED')
          RETURNING attempt_count, version
          """,
      nativeQuery = true)
  List<Object[]> claim(
      @Param("id") UUID id,
      @Param("version") long version,
      @Param("now") Instant now,
      @Param("lockedUntil") Instant lockedUntil);

  /** Gives back a lease taken by {@link #leaseDue} when the message could not be published. */
  @Modifying
  @Query(
      value = "UPDATE deliveries SET locked_until = NULL WHERE id = :id AND version = :version",
      nativeQuery = true)
  int releaseLease(@Param("id") UUID id, @Param("version") long version);

  /** Records the outcome of a claimed attempt; 0 rows when the claim was superseded. */
  @Modifying
  @Query(
      value =
          """
          UPDATE deliveries SET status = :status, last_attempt_at = :startedAt,
                 last_response_status = CAST(:code AS integer), last_error = CAST(:error AS varchar), locked_until = NULL,
                 next_attempt_at = CAST(:nextAttemptAt AS timestamptz), version = version + 1,
                 updated_at = :now
           WHERE id = :id AND version = :claimedVersion
          """,
      nativeQuery = true)
  int recordResult(
      @Param("id") UUID id,
      @Param("claimedVersion") long claimedVersion,
      @Param("status") String status,
      @Param("startedAt") Instant startedAt,
      @Param("code") Integer code,
      @Param("error") String error,
      @Param("nextAttemptAt") Instant nextAttemptAt,
      @Param("now") Instant now);
}
