package io.github.joseferrao20.hookrelay.admin;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin-only routes (the security chain requires ROLE_ADMIN on {@code /api/v1/admin/**}). */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

  private final BulkRetryService bulkRetry;
  private final ReplayService replay;

  public AdminController(BulkRetryService bulkRetry, ReplayService replay) {
    this.bulkRetry = bulkRetry;
    this.replay = replay;
  }

  @PostMapping("/deliveries/retry")
  public ResponseEntity<BulkRetryResponse> bulkRetry(@Valid @RequestBody BulkRetryRequest request) {
    return ResponseEntity.accepted().body(bulkRetry.retry(request));
  }

  @PostMapping("/endpoints/{id}/recover")
  public ResponseEntity<RecoverResponse> recover(
      @PathVariable UUID id, @Valid @RequestBody RecoverRequest request) {
    return ResponseEntity.accepted().body(replay.recover(id, request));
  }
}
