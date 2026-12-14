package io.github.joseferrao20.hookrelay.admin;

import java.util.List;
import java.util.UUID;

public record ReplayRequest(List<UUID> endpointIds) {}
