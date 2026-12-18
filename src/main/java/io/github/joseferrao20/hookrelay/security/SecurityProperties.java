package io.github.joseferrao20.hookrelay.security;

import io.github.joseferrao20.hookrelay.common.EncryptionKeyring;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Security settings. There are no production defaults for the API keys and the encryption key: the
 * application refuses to start without at least one configuration API key (normal or admin) and
 * without an encryption key.
 */
@Validated
@ConfigurationProperties("hookrelay.security")
public record SecurityProperties(
    @DefaultValue List<@NotBlank String> apiKeys,
    @DefaultValue List<@NotBlank String> adminApiKeys,
    String secretEncryptionKey,
    @DefaultValue List<String> secretEncryptionKeys,
    @DefaultValue("v1") String secretEncryptionPrimaryKeyId,
    @DefaultValue Ssrf ssrf,
    Duration apiKeyCacheTtl) {

  /** Default for {@code api-key-cache-ttl}. */
  public static final Duration DEFAULT_API_KEY_CACHE_TTL = Duration.ofSeconds(10);

  static final String NO_KEYS_MESSAGE =
      "configure at least one API key (hookrelay.security.api-keys or"
          + " hookrelay.security.admin-api-keys)";

  /**
   * Fails fast (at binding) on short keys, duplicate names, keys listed twice, no configuration key
   * at all and a negative cache TTL. A blank TTL means unset.
   */
  public SecurityProperties {
    if (ApiKeys.parse(apiKeys, adminApiKeys).isEmpty()) {
      throw new IllegalArgumentException(NO_KEYS_MESSAGE);
    }
    if (apiKeyCacheTtl == null) {
      apiKeyCacheTtl = DEFAULT_API_KEY_CACHE_TTL;
    }
    if (apiKeyCacheTtl.isNegative()) {
      throw new IllegalArgumentException(
          "hookrelay.security.api-key-cache-ttl must not be negative");
    }
    keyring(secretEncryptionKey, secretEncryptionKeys, secretEncryptionPrimaryKeyId);
  }

  private static EncryptionKeyring keyring(String legacy, List<String> keys, String primary) {
    return EncryptionKeyring.of(legacy, keys, primary);
  }

  /** The validated encryption keyring. */
  public EncryptionKeyring keyring() {
    return keyring(secretEncryptionKey, secretEncryptionKeys, secretEncryptionPrimaryKeyId);
  }

  /** All configured keys, parsed. */
  public List<ApiKeys.Entry> keyEntries() {
    return ApiKeys.parse(apiKeys, adminApiKeys);
  }

  public record Ssrf(
      @DefaultValue("false") boolean allowPrivateNetworks,
      @DefaultValue List<String> allowedHosts) {}
}
