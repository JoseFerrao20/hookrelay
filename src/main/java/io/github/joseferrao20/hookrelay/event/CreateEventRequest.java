package io.github.joseferrao20.hookrelay.event;

import io.github.joseferrao20.hookrelay.common.EventTypes;
import io.github.joseferrao20.hookrelay.common.JsonObject;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import tools.jackson.databind.JsonNode;

public record CreateEventRequest(
    @NotNull @Pattern(regexp = EventTypes.PATTERN) String eventType,
    @NotNull @JsonObject JsonNode payload) {}
