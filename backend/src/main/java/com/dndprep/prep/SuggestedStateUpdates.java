package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(requiredProperties = {"emotionalTone", "activeHooks"})
public record SuggestedStateUpdates(String emotionalTone, java.util.List<String> activeHooks) {}
