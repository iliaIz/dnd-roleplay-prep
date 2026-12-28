package com.dndprep.identity.internal;

import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

public record ConfiguredOAuth2Clients(
    @Nullable ClientRegistrationRepository repository,
    boolean googleEnabled,
    boolean discordEnabled
) {
    public boolean hasAnyProvider() {
        return repository != null;
    }
}
