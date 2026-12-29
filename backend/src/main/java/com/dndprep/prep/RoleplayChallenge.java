package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(requiredProperties = {"id", "characterId", "title", "triggerCue", "status", "createdAt", "updatedAt"})
public record RoleplayChallenge(
    UUID id,
    UUID characterId,
    @Nullable @Schema(nullable = true) UUID sourceSessionId,
    String title,
    String triggerCue,
    RoleplayChallengeStatus status,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt
) {}
