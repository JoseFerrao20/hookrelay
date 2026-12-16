package io.github.joseferrao20.hookrelay.encryption;

import java.util.List;

public record EncryptionStatusResponse(
    String primaryKeyId,
    List<String> configuredKeyIds,
    List<StoredValues> storedValues,
    long pendingReencryption) {

  public record StoredValues(String keyId, boolean configured, long count) {}
}
