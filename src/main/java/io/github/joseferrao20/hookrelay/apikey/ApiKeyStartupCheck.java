package io.github.joseferrao20.hookrelay.apikey;

import io.github.joseferrao20.hookrelay.security.ApiKeys;
import io.github.joseferrao20.hookrelay.security.SecurityProperties;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Refuses to start when a configuration key clashes with a database key (same name, or the same
 * key). Called by {@code SecretBackfill} right after the encryption key check, so it runs after
 * Flyway and before the RabbitMQ listeners and the poller. Messages never contain a key or a hash.
 */
@Component
public class ApiKeyStartupCheck {

  private final SecurityProperties props;
  private final ApiKeyRepository repository;

  public ApiKeyStartupCheck(SecurityProperties props, ApiKeyRepository repository) {
    this.props = props;
    this.repository = repository;
  }

  /**
   * @throws IllegalStateException on a name or key clash
   */
  public void verify() {
    Set<String> dbNames = new HashSet<>(repository.allNames());
    Set<String> dbHashes = new HashSet<>(repository.allHashes());
    for (ApiKeys.Entry e : props.keyEntries()) {
      if (dbNames.contains(e.name())) {
        throw new IllegalStateException(
            "API key name '"
                + e.name()
                + "' is used both in configuration and in the database. Rename the configured"
                + " key; see docs/runbooks/ApiKeyManagement.md");
      }
    }
    for (ApiKeys.Entry e : props.keyEntries()) {
      if (dbHashes.contains(ApiKeyMaterial.hash(e.key()))) {
        throw new IllegalStateException(
            "A configured API key (name '"
                + e.name()
                + "') is also stored in the database. Remove it from configuration; see"
                + " docs/runbooks/ApiKeyManagement.md");
      }
    }
  }
}
