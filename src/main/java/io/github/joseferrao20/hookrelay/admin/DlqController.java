package io.github.joseferrao20.hookrelay.admin;

import io.github.joseferrao20.hookrelay.common.FieldValidationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Admin-only DLQ operations. */
@RestController
@RequestMapping("/api/v1/admin/dlq")
public class DlqController {

  public record RedriveRequest(@Min(1) @Max(10000) Integer limit) {}

  public record PurgeRequest(String confirm) {}

  private final DlqService service;

  public DlqController(DlqService service) {
    this.service = service;
  }

  @GetMapping
  public DlqService.DlqPeek peek(@RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
    return service.peek(limit);
  }

  @PostMapping("/redrive")
  public ResponseEntity<Map<String, Integer>> redrive(
      @Valid @RequestBody(required = false) RedriveRequest request) {
    int limit = request == null || request.limit() == null ? 100 : request.limit();
    return ResponseEntity.accepted().body(Map.of("redriven", service.redrive(limit)));
  }

  @PostMapping("/purge")
  public Map<String, Integer> purge(@RequestBody PurgeRequest request) {
    if (!"PURGE".equals(request.confirm())) {
      throw new FieldValidationException("confirm", "must be exactly \"PURGE\"");
    }
    return Map.of("purged", service.purge());
  }
}
