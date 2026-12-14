package io.github.joseferrao20.hookrelay.admin;

public record BulkRetryResponse(long matched, long requeued, boolean dryRun) {}
