package io.github.joseferrao20.hookrelay.apikey;

import io.github.joseferrao20.hookrelay.audit.AuditService;
import io.github.joseferrao20.hookrelay.common.ConflictException;
import io.github.joseferrao20.hookrelay.common.NotFoundException;
import io.github.joseferrao20.hookrelay.common.PageResponse;
import io.github.joseferrao20.hookrelay.security.ApiKeys;
import io.github.joseferrao20.hookrelay.security.SecurityProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Creates, lists and revokes database API keys. */
@Service
public class ApiKeyService {

  private final ApiKeyRepository repository;
  private final AuditService audit;
  private final ApiKeyLookup lookup;
  private final Clock clock;
  private final Set<String> configuredNames;

  public ApiKeyService(
      ApiKeyRepository repository,
      AuditService audit,
      ApiKeyLookup lookup,
      Clock clock,
      SecurityProperties props) {
    this.repository = repository;
    this.audit = audit;
    this.lookup = lookup;
    this.clock = clock;
    this.configuredNames =
        props.keyEntries().stream().map(ApiKeys.Entry::name).collect(Collectors.toSet());
  }

  @Transactional
  public ApiKeyCreatedResponse create(CreateApiKeyRequest request) {
    if (configuredNames.contains(request.name()) || repository.nameExists(request.name())) {
      throw nameTaken(request.name());
    }
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    String key = ApiKeyMaterial.generate();
    ApiKeyRow row =
        new ApiKeyRow(
            UUID.randomUUID(),
            request.name(),
            ApiKeyRole.valueOf(request.role()),
            ApiKeyMaterial.hash(key),
            ApiKeyMaterial.displayPrefix(key),
            request.description(),
            now,
            caller(),
            request.expiresAt() == null ? null : request.expiresAt().truncatedTo(ChronoUnit.MICROS),
            null,
            null,
            null);
    try {
      repository.insert(row);
    } catch (DuplicateKeyException e) {
      throw nameTaken(request.name());
    }
    audit.record(
        AuditService.API_KEY_CREATE,
        "api_key",
        row.id(),
        AuditService.details(
            "name",
            row.name(),
            "role",
            row.role().name(),
            "expiresAt",
            row.expiresAt() == null ? null : row.expiresAt().toString()));
    return ApiKeyCreatedResponse.from(ApiKeyResponse.from(row, now), key);
  }

  @Transactional(readOnly = true)
  public PageResponse<ApiKeyResponse> list(ApiKeyState state, ApiKeyRole role, int page, int size) {
    Instant now = clock.instant();
    long total = repository.count(state, role, now);
    List<ApiKeyResponse> content =
        repository.list(state, role, now, page * size, size).stream()
            .map(r -> ApiKeyResponse.from(r, now))
            .toList();
    int pages = (int) ((total + size - 1) / size);
    return new PageResponse<>(content, page, size, total, pages);
  }

  @Transactional(readOnly = true)
  public ApiKeyResponse get(UUID id) {
    return ApiKeyResponse.from(find(id), clock.instant());
  }

  /** Idempotent: revoking a revoked key changes nothing and writes no audit row. */
  @Transactional
  public ApiKeyResponse revoke(UUID id) {
    ApiKeyRow existing = find(id);
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    if (repository.revoke(id, caller(), now)) {
      audit.record(
          AuditService.API_KEY_REVOKE,
          "api_key",
          id,
          AuditService.details("name", existing.name(), "role", existing.role().name()));
      evictAfterCommit(existing.keyHash());
    }
    return ApiKeyResponse.from(find(id), now);
  }

  private void evictAfterCommit(String hash) {
    lookup.evict(hash);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              lookup.evict(hash);
            }
          });
    }
  }

  private ApiKeyRow find(UUID id) {
    return repository
        .findById(id)
        .orElseThrow(() -> new NotFoundException("API key " + id + " not found"));
  }

  private static ConflictException nameTaken(String name) {
    return new ConflictException("API key name '" + name + "' is already in use");
  }

  private static String caller() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.getName() != null ? auth.getName() : "system";
  }
}
