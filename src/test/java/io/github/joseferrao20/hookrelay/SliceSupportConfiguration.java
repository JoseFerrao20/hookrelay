package io.github.joseferrao20.hookrelay;

import io.github.joseferrao20.hookrelay.common.ProblemDetailJsonConfig;
import io.github.joseferrao20.hookrelay.config.ClockConfig;
import io.github.joseferrao20.hookrelay.limits.ApiRateLimiter;
import io.github.joseferrao20.hookrelay.limits.LimitsConfig;
import io.github.joseferrao20.hookrelay.observability.HookrelayMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Beans that the security chain, the body limit filter and the error body format need in
 * {@code @WebMvcTest} slices.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({
  LimitsConfig.class,
  ApiRateLimiter.class,
  HookrelayMetrics.class,
  ClockConfig.class,
  ProblemDetailJsonConfig.class
})
public class SliceSupportConfiguration {

  @Bean
  MeterRegistry meterRegistry() {
    return new SimpleMeterRegistry();
  }
}
