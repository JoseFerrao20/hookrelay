package io.github.joseferrao20.hookrelay.security;

import io.github.joseferrao20.hookrelay.common.EncryptionKeyring;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Security settings. There are no production defaults for the API keys and the encryption key: the
 * application refuses to start without them.
 */
@Validated
@ConfigurationProperties("hookrelay.security")
public record SecurityProperties(
    @NotEmpty List<@NotBlank String> apiKeys,
    @DefaultValue List<@NotBlank String> adminApiKeys,
    String secretEncryptionKey,
    @DefaultValue List<String> secretEncryptionKeys,
    @DefaultValue("v1") String secretEncryptionPrimaryKeyId,
    @DefaultValue Ssrf ssrf) {

  /** Fails fast (at binding) on short keys, duplicate names and keys listed twice. */
  public SecurityProperties {
    ApiKeys.parse(apiKeys, adminApiKeys);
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
