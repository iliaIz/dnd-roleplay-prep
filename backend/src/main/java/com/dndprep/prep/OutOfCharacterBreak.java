package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(requiredProperties = {"quote", "violatedRule", "alternativeLine", "explanation"})
public record OutOfCharacterBreak(
    String quote,
    String violatedRule,
    String alternativeLine,
    String explanation
) {}
