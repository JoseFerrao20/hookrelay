package io.github.joseferrao20.hookrelay.apikey;

import io.github.joseferrao20.hookrelay.common.PageResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Admin-only API key management (ROLE_ADMIN is enforced by the security chain). */
@Tag(name = "admin")
@RestController
@RequestMapping("/api/v1/admin/api-keys")
public class ApiKeyController {

  private final ApiKeyService service;

  public ApiKeyController(ApiKeyService service) {
    this.service = service;
  }

  @PostMapping
  public ResponseEntity<ApiKeyCreatedResponse> create(
      @Valid @RequestBody CreateApiKeyRequest request) {
    ApiKeyCreatedResponse created = service.create(request);
    return ResponseEntity.created(URI.create("/api/v1/admin/api-keys/" + created.id()))
        .body(created);
  }

  @GetMapping
  public PageResponse<ApiKeyResponse> list(
      @RequestParam(required = false) ApiKeyState state,
      @RequestParam(required = false) ApiKeyRole role,
      @RequestParam(defaultValue = "0") @Min(0) int page,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
    return service.list(state, role, page, size);
  }

  @GetMapping("/{id}")
  public ApiKeyResponse get(@PathVariable UUID id) {
    return service.get(id);
  }

  @PostMapping("/{id}/revoke")
  public ApiKeyResponse revoke(@PathVariable UUID id) {
    return service.revoke(id);
  }
}
