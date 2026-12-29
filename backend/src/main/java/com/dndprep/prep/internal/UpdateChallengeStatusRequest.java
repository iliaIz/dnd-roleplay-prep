package com.dndprep.prep.internal;

import com.dndprep.prep.RoleplayChallengeStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
record UpdateChallengeStatusRequest(@NotNull RoleplayChallengeStatus status) {}
