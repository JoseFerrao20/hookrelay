package io.github.joseferrao20.hookrelay.limits;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.joseferrao20.hookrelay.observability.HookrelayMetrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Applies the per-key rate limit to authenticated {@code /api/v1/**} requests. It runs after API
 * key authentication inside the security chain; anonymous requests pass through and get their 401
 * from the entry point. Not a Spring bean on purpose, so it only runs inside that chain.
 */
public class RateLimitFilter extends OncePerRequestFilter {

  private final ApiRateLimiter limiter;
  private final HookrelayMetrics metrics;
  private final ObjectMapper mapper;

  public RateLimitFilter(ApiRateLimiter limiter, HookrelayMetrics metrics, ObjectMapper mapper) {
    this.limiter = limiter;
    this.metrics = metrics;
    this.mapper = mapper;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !limiter.enabled() || !request.getRequestURI().startsWith("/api/v1/");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth == null || !auth.isAuthenticated() || auth.getName() == null) {
      chain.doFilter(request, response);
      return;
    }
    ApiRateLimiter.Decision decision = limiter.tryAcquire(auth.getName());
    if (decision.allowed()) {
      chain.doFilter(request, response);
      return;
    }
    metrics.apiRateLimited(auth.getName());
    response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(decision.retryAfterSeconds()));
    ProblemResponses.write(
        mapper, response, HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded for this API key");
  }
}
