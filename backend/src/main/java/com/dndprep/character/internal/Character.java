package com.dndprep.character.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.UUID;

@Schema(requiredProperties = {
    "id", "campaignId", "name", "archetype", "coreIdentity", "voiceProfile", "sessionState",
    "version", "createdAt", "updatedAt"
})
record Character(
    UUID id,
    UUID campaignId,
    @Schema(minLength = 1, maxLength = 200) String name,
    @Schema(maxLength = 200) String archetype,
    CoreIdentity coreIdentity,
    VoiceProfile voiceProfile,
    SessionState sessionState,
    @Schema(minimum = "1") int version,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt
) {}
