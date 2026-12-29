package com.dndprep.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(requiredProperties = {"items", "page", "size", "total"})
record LoreSearchPage(
    List<LoreSearchItem> items,
    @Schema(minimum = "0") int page,
    @Schema(minimum = "1", maximum = "100") int size,
    @Schema(minimum = "0") int total
) {}
