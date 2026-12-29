package com.dndprep.campaign.internal;

import com.dndprep.campaign.WorldLaws;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.UUID;

@Schema(requiredProperties = {"id", "title", "tone", "worldLaws", "version", "createdAt", "updatedAt"})
record Campaign(
    UUID id,
    @Schema(minLength = 1, maxLength = 200) String title,
    @Schema(maxLength = 200) String tone,
    WorldLaws worldLaws,
    @Schema(minimum = "1") int version,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt
) {}
