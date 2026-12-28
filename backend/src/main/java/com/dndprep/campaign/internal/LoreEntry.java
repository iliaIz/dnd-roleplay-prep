package com.dndprep.campaign.internal;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Schema(requiredProperties = {
    "id", "campaignId", "entryType", "title", "content", "tags", "pinned", "version", "createdAt", "updatedAt"
})
record LoreEntry(
    UUID id,
    UUID campaignId,
    LoreEntryType entryType,
    @Schema(minLength = 1, maxLength = 200) String title,
    @Schema(maxLength = 20000) String content,
    @ArraySchema(maxItems = 20, uniqueItems = true, schema = @Schema(minLength = 1, maxLength = 50))
    List<String> tags,
    boolean pinned,
    @Schema(minimum = "1") int version,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt
) {}
