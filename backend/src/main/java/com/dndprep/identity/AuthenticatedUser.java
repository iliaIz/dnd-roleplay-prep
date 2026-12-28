package com.dndprep.identity;

import java.io.Serializable;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record AuthenticatedUser(
    UUID userId,
    String displayName,
    @Nullable String avatarUrl,
    String role
) implements Serializable {
}
