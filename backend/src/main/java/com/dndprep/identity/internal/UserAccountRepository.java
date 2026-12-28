package com.dndprep.identity.internal;

import com.dndprep.identity.AuthenticatedUser;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public interface UserAccountRepository {

    AuthenticatedUser upsertOAuthUser(
        String provider,
        String providerSubject,
        String displayName,
        @Nullable String avatarUrl,
        @Nullable String email
    );

    @Nullable AuthenticatedUser findById(UUID userId);
}
