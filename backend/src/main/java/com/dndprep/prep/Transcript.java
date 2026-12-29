package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(requiredProperties = {"schemaVersion", "turns"})
public record Transcript(
    @Schema(minimum = "1", maximum = "1") int schemaVersion,
    List<TranscriptTurn> turns
) {
    public static Transcript empty() {
        return new Transcript(1, List.of());
    }
}
