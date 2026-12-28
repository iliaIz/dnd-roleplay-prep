package com.dndprep.identity.internal;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Available authentication mechanisms for the current environment")
public record AuthProvidersResponse(
    @Schema(description = "Google OAuth2 login enabled", requiredMode = Schema.RequiredMode.REQUIRED) boolean google,
    @Schema(description = "Discord OAuth2 login enabled", requiredMode = Schema.RequiredMode.REQUIRED) boolean discord,
    @Schema(description = "Local development login endpoint enabled", requiredMode = Schema.RequiredMode.REQUIRED) boolean devLogin
) {
}
