package com.dndprep.ai.internal;

import com.dndprep.prep.RoleplayChallenge;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

@Schema(requiredProperties = {"sessionId", "challenges"})
record GeneratedChallengesResponse(
    UUID sessionId,
    @ArraySchema(arraySchema = @Schema(description = "Created ACTIVE challenges"))
    List<RoleplayChallenge> challenges
) {}
