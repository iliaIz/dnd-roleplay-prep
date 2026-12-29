package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(requiredProperties = {"quote", "trait", "explanation"})
public record InCharacterHit(String quote, String trait, String explanation) {}
