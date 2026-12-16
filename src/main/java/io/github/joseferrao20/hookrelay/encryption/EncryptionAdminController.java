package io.github.joseferrao20.hookrelay.encryption;

import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin-only encryption key rotation endpoints (ROLE_ADMIN is enforced by the security chain). */
@Tag(name = "admin")
@RestController
@RequestMapping("/api/v1/admin/encryption")
public class EncryptionAdminController {

  private final EncryptionAdminService service;

  public EncryptionAdminController(EncryptionAdminService service) {
    this.service = service;
  }

  @GetMapping
  public EncryptionStatusResponse status() {
    return service.status();
  }

  @PostMapping("/reencrypt")
  public ReencryptResponse reencrypt() {
    return service.reencrypt();
  }
}
