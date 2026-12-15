package io.github.joseferrao20.hookrelay.common;

import java.net.URI;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * Spring Framework 6 set a problem detail's {@code instance} to the request URI when it was empty;
 * Spring Framework 7 no longer does. Error bodies are frozen, so this restores the Spring Boot 3
 * behaviour for every problem detail written by Spring MVC.
 */
@RestControllerAdvice
public class ProblemDetailInstanceAdvice implements ResponseBodyAdvice<Object> {

  @Override
  public boolean supports(
      MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
    return true;
  }

  @Override
  public Object beforeBodyWrite(
      Object body,
      MethodParameter returnType,
      MediaType selectedContentType,
      Class<? extends HttpMessageConverter<?>> selectedConverterType,
      ServerHttpRequest request,
      ServerHttpResponse response) {
    if (body instanceof ProblemDetail problem
        && problem.getInstance() == null
        && request instanceof ServletServerHttpRequest servletRequest) {
      problem.setInstance(URI.create(servletRequest.getServletRequest().getRequestURI()));
    }
    return body;
  }
}
