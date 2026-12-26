package io.github.joseferrao20.hookrelay.security;

import io.github.joseferrao20.hookrelay.apikey.ApiKeyLookup;
import io.github.joseferrao20.hookrelay.limits.ApiRateLimiter;
import io.github.joseferrao20.hookrelay.limits.RateLimitFilter;
import io.github.joseferrao20.hookrelay.observability.HookrelayMetrics;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import tools.jackson.databind.ObjectMapper;

/** Stateless API-key authentication; everything except health, info and API docs needs a key. */
@Configuration
@EnableConfigurationProperties(SecurityProperties.class)
public class SecurityConfig {

  static final String[] PUBLIC_PATHS = {
    "/actuator/health",
    "/actuator/health/**",
    "/actuator/info",
    "/v3/api-docs",
    "/v3/api-docs/**",
    "/swagger-ui/**",
    "/swagger-ui.html"
  };

  @Bean
  SecurityFilterChain apiSecurityFilterChain(
      HttpSecurity http,
      SecurityProperties props,
      ObjectMapper mapper,
      ApiRateLimiter limiter,
      HookrelayMetrics metrics,
      ObjectProvider<ApiKeyLookup> databaseKeys)
      throws Exception {
    ApiKeyAuthFilter filter =
        new ApiKeyAuthFilter(
            new ApiKeyAuthenticator(props.keyEntries(), databaseKeys.getIfAvailable()));
    http.csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(PUBLIC_PATHS)
                    .permitAll()
                    .requestMatchers("/api/v1/admin/**")
                    .hasRole("ADMIN")
                    .anyRequest()
                    .authenticated())
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(new ProblemAuthenticationEntryPoint(mapper))
                    .accessDeniedHandler(new ProblemAccessDeniedHandler(mapper)))
        .addFilterBefore(filter, UsernamePasswordAuthenticationFilter.class)
        .addFilterAfter(new RateLimitFilter(limiter, metrics, mapper), ApiKeyAuthFilter.class);
    return http.build();
  }
}
