package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(requiredProperties = {"title", "triggerCue"})
public record NewChallenge(String title, String triggerCue) {}
