package io.github.joseferrao20.hookrelay.limits;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.joseferrao20.hookrelay.observability.HookrelayMetrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects {@code /api/v1/**} bodies larger than {@code hookrelay.limits.max-body-bytes} with 413. A
 * declared {@code Content-Length} that is too large is rejected without reading; otherwise the
 * bytes actually read are counted (this covers chunked requests). Bodies are small by contract, so
 * an undeclared-length body is read into memory, at most the limit plus one byte.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class BodySizeLimitFilter extends OncePerRequestFilter {

  private final long max;
  private final HookrelayMetrics metrics;
  private final ObjectMapper mapper;

  public BodySizeLimitFilter(
      LimitsProperties props, HookrelayMetrics metrics, ObjectMapper mapper) {
    this.max = props.maxBodyBytes();
    this.metrics = metrics;
    this.mapper = mapper;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !request.getRequestURI().startsWith("/api/v1/");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    long declared = request.getContentLengthLong();
    if (declared > max) {
      reject(response);
      return;
    }
    if (declared >= 0) {
      chain.doFilter(request, response);
      return;
    }
    byte[] body = request.getInputStream().readNBytes((int) Math.min(max + 1, Integer.MAX_VALUE));
    if (body.length > max) {
      reject(response);
      return;
    }
    if (body.length == 0) {
      chain.doFilter(request, response);
      return;
    }
    chain.doFilter(new BufferedBodyRequest(request, body), response);
  }

  private void reject(HttpServletResponse response) throws IOException {
    metrics.payloadTooLarge();
    response.setHeader("Connection", "close");
    ProblemResponses.write(
        mapper, response, HttpStatus.PAYLOAD_TOO_LARGE, "Request body exceeds " + max + " bytes");
  }

  private static final class BufferedBodyRequest extends HttpServletRequestWrapper {
    private final byte[] body;

    BufferedBodyRequest(HttpServletRequest request, byte[] body) {
      super(request);
      this.body = body;
    }

    @Override
    public ServletInputStream getInputStream() {
      ByteArrayInputStream in = new ByteArrayInputStream(body);
      return new ServletInputStream() {
        @Override
        public int read() {
          return in.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
          return in.read(b, off, len);
        }

        @Override
        public boolean isFinished() {
          return in.available() == 0;
        }

        @Override
        public boolean isReady() {
          return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
          throw new UnsupportedOperationException();
        }
      };
    }

    @Override
    public BufferedReader getReader() {
      String enc = getCharacterEncoding();
      Charset cs = enc != null ? Charset.forName(enc) : StandardCharsets.UTF_8;
      return new BufferedReader(new InputStreamReader(getInputStream(), cs));
    }

    @Override
    public int getContentLength() {
      return body.length;
    }

    @Override
    public long getContentLengthLong() {
      return body.length;
    }
  }
}
