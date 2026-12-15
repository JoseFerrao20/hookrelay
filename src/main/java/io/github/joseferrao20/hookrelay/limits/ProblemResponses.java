package io.github.joseferrao20.hookrelay.limits;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import tools.jackson.databind.ObjectMapper;

/** Writes a Problem Details body straight to the servlet response (used by filters). */
final class ProblemResponses {

  private ProblemResponses() {}

  static void write(
      ObjectMapper mapper, HttpServletResponse response, HttpStatus status, String detail)
      throws IOException {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    if (status.value() == 413) {
      // Spring Framework 7 renamed the reason phrase to "Content Too Large"; the API keeps the old
      // title.
      problem.setTitle("Payload Too Large");
    }
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    mapper.writeValue(response.getOutputStream(), problem);
  }
}
