package io.github.joseferrao20.hookrelay.encryption;

public record ReencryptResponse(
    String primaryKeyId, long reencrypted, long skipped, long failed, long pendingReencryption) {}
