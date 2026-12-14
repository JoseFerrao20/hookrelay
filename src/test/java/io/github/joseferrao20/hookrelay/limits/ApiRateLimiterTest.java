package io.github.joseferrao20.hookrelay.limits;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ApiRateLimiterTest {

  private static final class FakeClock extends Clock {
    Instant now = Instant.parse("2030-01-01T00:00:00Z");

    @Override
    public java.time.ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @Test
  void retryAfterIsWholeSecondsUntilOneToken() {
    FakeClock clock = new FakeClock();
    ApiRateLimiter limiter =
        new ApiRateLimiter(
            new LimitsProperties(new LimitsProperties.Api(true, 0.5, 1), 1000), clock);
    assertThat(limiter.tryAcquire("k").allowed()).isTrue();
    ApiRateLimiter.Decision d = limiter.tryAcquire("k");
    assertThat(d.allowed()).isFalse();
    assertThat(d.retryAfterSeconds()).isEqualTo(2);
    clock.now = clock.now.plus(Duration.ofSeconds(1));
    assertThat(limiter.tryAcquire("k").retryAfterSeconds()).isEqualTo(1);
    clock.now = clock.now.plus(Duration.ofSeconds(1));
    assertThat(limiter.tryAcquire("k").allowed()).isTrue();
  }
}
