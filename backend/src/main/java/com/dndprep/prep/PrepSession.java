package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(requiredProperties = {
    "id", "characterId", "mode", "status", "promptVersion", "attachedLoreIds", "transcript",
    "sessionAnchors", "startedAt", "createdAt", "updatedAt"
})
public record PrepSession(
    UUID id,
    UUID characterId,
    PrepSessionMode mode,
    PrepSessionStatus status,
    String promptVersion,
    List<UUID> attachedLoreIds,
    Transcript transcript,
    @Nullable @Schema(nullable = true) CoachFeedback coachFeedback,
    SessionAnchors sessionAnchors,
    OffsetDateTime startedAt,
    @Nullable @Schema(nullable = true) OffsetDateTime completedAt,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt
) {}
