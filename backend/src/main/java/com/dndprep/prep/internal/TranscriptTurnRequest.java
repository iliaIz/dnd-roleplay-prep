package com.dndprep.prep.internal;

import com.dndprep.prep.TranscriptTurnRole;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
record TranscriptTurnRequest(
    @NotNull TranscriptTurnRole role,
    @NotBlank @Size(max = 4000) String content
) {}
