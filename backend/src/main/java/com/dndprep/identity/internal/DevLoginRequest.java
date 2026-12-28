package com.dndprep.identity.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

@Schema(description = "Local development sign-in payload (disabled in production)")
public record DevLoginRequest(
    @Schema(description = "Stable local developer handle", example = "gm_alex")
    @NotBlank
    @Size(min = 2, max = 64)
    @Pattern(regexp = "^[a-zA-Z0-9._-]+$", message = "Only letters, digits, '.', '_' and '-' are allowed")
    String username,

    @Schema(description = "Optional display name shown in UI", example = "Master Alex")
    @Size(max = 80)
    @Nullable String displayName
) {
}
