package io.github.joseferrao20.hookrelay.limits;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** In-memory token bucket per API key name. Per instance; not shared between instances. */
@Component
public class ApiRateLimiter {

  /** Result of a {@link #tryAcquire} call; {@code retryAfterSeconds} is 0 when allowed. */
  public record Decision(boolean allowed, long retryAfterSeconds) {}

  private static final class Bucket {
    double tokens;
    long lastNanos;
  }

  private final LimitsProperties.Api props;
  private final Clock clock;
  private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

  public ApiRateLimiter(LimitsProperties props, Clock clock) {
    this.props = props.api();
    this.clock = clock;
  }

  public boolean enabled() {
    return props.enabled();
  }

  public Decision tryAcquire(String keyName) {
    long now = nanos();
    Bucket b =
        buckets.computeIfAbsent(
            keyName,
            k -> {
              Bucket nb = new Bucket();
              nb.tokens = props.burst();
              nb.lastNanos = now;
              return nb;
            });
    synchronized (b) {
      double elapsedSeconds = Math.max(0, now - b.lastNanos) / 1e9;
      b.tokens = Math.min(props.burst(), b.tokens + elapsedSeconds * props.rate());
      b.lastNanos = now;
      if (b.tokens >= 1.0) {
        b.tokens -= 1.0;
        return new Decision(true, 0);
      }
      long wait = (long) Math.ceil((1.0 - b.tokens) / props.rate());
      return new Decision(false, Math.max(1, wait));
    }
  }

  private long nanos() {
    var i = clock.instant();
    return i.getEpochSecond() * 1_000_000_000L + i.getNano();
  }
}
