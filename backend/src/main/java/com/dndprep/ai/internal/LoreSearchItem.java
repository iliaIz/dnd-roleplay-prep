package com.dndprep.ai.internal;

import com.dndprep.campaign.LoreEntryType;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

@Schema(requiredProperties = {"entryId", "title", "entryType", "tags", "pinned", "score", "matchedBy", "snippet"})
record LoreSearchItem(
    UUID entryId,
    String title,
    LoreEntryType entryType,
    List<String> tags,
    boolean pinned,
    @Schema(minimum = "0", exclusiveMinimum = true) double score,
    @ArraySchema(minItems = 1, uniqueItems = true) List<MatchedBy> matchedBy,
    @Schema(maxLength = 240) String snippet
) {
    enum MatchedBy { FTS, TRGM, VECTOR }
}
