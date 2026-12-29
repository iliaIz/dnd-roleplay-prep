package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(requiredProperties = {"schemaVersion", "anchors"})
public record SessionAnchors(
    @Schema(minimum = "1", maximum = "1") int schemaVersion,
    List<String> anchors
) {
    public static SessionAnchors empty() {
        return new SessionAnchors(1, List.of());
    }
}
