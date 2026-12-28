package com.dndprep.identity.internal;

import com.dndprep.identity.AuthenticatedUser;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "Currently authenticated user profile")
public record CurrentUserResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String displayName,
    @Nullable String avatarUrl,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String role
) {

    public static CurrentUserResponse from(AuthenticatedUser user) {
        return new CurrentUserResponse(user.userId(), user.displayName(), user.avatarUrl(), user.role());
    }
}
