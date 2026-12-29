package com.dndprep.prep.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
record TranscriptRequest(
    @NotNull @Size(min = 1, max = 200) List<@NotNull @Valid TranscriptTurnRequest> turns
) {}
