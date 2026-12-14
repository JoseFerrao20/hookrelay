package io.github.joseferrao20.hookrelay.observability;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ObservabilityConfig {

  /**
   * Drops the scheduled-task observation: the 1-second poller tick and the sampler would otherwise
   * create a trace every second. The poller opens its own observation when it leased rows.
   */
  @Bean
  ObservationPredicate dropScheduledTicks() {
    return (name, context) -> !"tasks.scheduled.execution".equals(name);
  }
}
