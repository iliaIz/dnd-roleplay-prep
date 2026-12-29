package com.dndprep.character.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.UUID;

@Schema(requiredProperties = {"id", "characterId", "title", "triggerCue", "status", "createdAt", "updatedAt"})
record RoleplayChallenge(
    UUID id,
    UUID characterId,
    String title,
    String triggerCue,
    Status status,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt
) {
    enum Status { ACTIVE, COMPLETED, SKIPPED }
}
