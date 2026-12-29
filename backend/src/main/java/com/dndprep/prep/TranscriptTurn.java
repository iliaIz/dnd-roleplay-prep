package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

@Schema(requiredProperties = {"role", "content", "createdAt"})
public record TranscriptTurn(
    TranscriptTurnRole role,
    String content,
    OffsetDateTime createdAt
) {}
