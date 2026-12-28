package com.dndprep.campaign.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(requiredProperties = {"items", "page", "size", "total"})
record LoreEntryPage(
    List<LoreEntry> items,
    @Schema(minimum = "0") int page,
    @Schema(minimum = "1", maximum = "100") int size,
    @Schema(minimum = "0") int total
) {}
