package com.dndprep.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
record AnswerBlitzRequest(
    @NotBlank @Size(min = 1, max = 2000) String content
) {}
