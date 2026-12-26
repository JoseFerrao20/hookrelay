package io.github.joseferrao20.hookrelay.apikey;

import io.github.joseferrao20.hookrelay.security.ApiKeyAuthenticator.Principal;
import io.github.joseferrao20.hookrelay.security.SecurityProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Authenticates database keys. Candidates that cannot be a database key never reach the database.
 * Lookups by hash go through a small per-instance cache (hits and misses, bounded, entries live
 * {@code api-key-cache-ttl}). A database failure never throws: the caller stays anonymous. Nothing
 * here logs a key or a hash.
 */
@Component
public class ApiKeyLookup {

  private static final Logger log = LoggerFactory.getLogger(ApiKeyLookup.class);

  static final int MAX_ENTRIES = 10_000;
  static final Duration TOUCH_INTERVAL = Duration.ofSeconds(60);

  /** A cached active key; {@code null} stands for a cached miss. */
  private record Cached(UUID id, String name, ApiKeyRole role, Instant expiresAt) {}

  private record Slot(Cached key, long loadedAtMillis) {}

  private final ApiKeyRepository repository;
  private final Clock clock;
  private final long ttlMillis;
  private final Map<String, Slot> cache =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Slot> eldest) {
          return size() > MAX_ENTRIES;
        }
      };
  private final Map<UUID, Long> lastTouchMillis = new ConcurrentHashMap<>();
  private final AtomicBoolean failing = new AtomicBoolean();

  public ApiKeyLookup(ApiKeyRepository repository, Clock clock, SecurityProperties props) {
    this.repository = repository;
    this.clock = clock;
    this.ttlMillis = props.apiKeyCacheTtl().toMillis();
  }

  public Optional<Principal> authenticate(String candidate) {
    if (!ApiKeyMaterial.looksLikeDatabaseKey(candidate)) {
      return Optional.empty();
    }
    try {
      String hash = ApiKeyMaterial.hash(candidate);
      Cached key = resolve(hash);
      Instant now = clock.instant();
      if (key == null || (key.expiresAt() != null && !key.expiresAt().isAfter(now))) {
        return Optional.empty();
      }
      touch(key.id(), now);
      return Optional.of(new Principal(key.name(), key.role() == ApiKeyRole.ADMIN));
    } catch (RuntimeException e) {
      if (failing.compareAndSet(false, true)) {
        log.warn(
            "API key lookup failed; database keys are rejected until it recovers ({})",
            e.getClass().getSimpleName());
      }
      return Optional.empty();
    }
  }

  /** Drops one hash from this instance's cache (used right after a local revoke). */
  public void evict(String keyHash) {
    synchronized (cache) {
      cache.remove(keyHash);
    }
  }

  private Cached resolve(String hash) {
    long nowMillis = clock.millis();
    if (ttlMillis > 0) {
      synchronized (cache) {
        Slot slot = cache.get(hash);
        if (slot != null && nowMillis - slot.loadedAtMillis() < ttlMillis) {
          return slot.key();
        }
      }
    }
    Cached loaded =
        repository
            .findByHash(hash)
            .filter(r -> r.revokedAt() == null)
            .map(r -> new Cached(r.id(), r.name(), r.role(), r.expiresAt()))
            .orElse(null);
    if (failing.compareAndSet(true, false)) {
      log.info("API key lookup recovered");
    }
    if (ttlMillis > 0) {
      synchronized (cache) {
        cache.put(hash, new Slot(loaded, nowMillis));
      }
    }
    return loaded;
  }

  /** At most once per interval per key and instance; the SQL condition covers other instances. */
  private void touch(UUID id, Instant now) {
    long nowMillis = now.toEpochMilli();
    Long last = lastTouchMillis.get(id);
    if (last != null && nowMillis - last < TOUCH_INTERVAL.toMillis()) {
      return;
    }
    lastTouchMillis.put(id, nowMillis);
    try {
      repository.touch(id, now, now.minus(TOUCH_INTERVAL));
    } catch (RuntimeException e) {
      log.debug("Could not update last_used_at ({})", e.getClass().getSimpleName());
    }
  }
}
