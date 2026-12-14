package io.github.joseferrao20.hookrelay.audit;

import io.github.joseferrao20.hookrelay.common.PageResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Admin-only (enforced by the security chain on {@code /api/v1/admin/**}). */
@RestController
@RequestMapping("/api/v1/admin/audit")
public class AuditController {

  private final AuditService service;

  public AuditController(AuditService service) {
    this.service = service;
  }

  @GetMapping
  public PageResponse<AuditEntryResponse> list(
      @RequestParam(required = false) String action,
      @RequestParam(required = false) String targetType,
      @RequestParam(required = false) UUID targetId,
      @RequestParam(required = false) String actor,
      @RequestParam(defaultValue = "0") @Min(0) int page,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
    return service.list(action, targetType, targetId, actor, page, size);
  }
}
