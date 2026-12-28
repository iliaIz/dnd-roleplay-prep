package com.dndprep.identity.internal;

import com.dndprep.identity.AuthenticatedUser;
import com.dndprep.identity.CurrentUserProvider;
import org.jspecify.annotations.Nullable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserProvisioningService implements CurrentUserProvider {

    private final UserAccountRepository userAccountRepository;

    public UserProvisioningService(UserAccountRepository userAccountRepository) {
        this.userAccountRepository = userAccountRepository;
    }

    @Transactional
    public AuthenticatedUser provisionExternalUser(
        String provider,
        String providerSubject,
        String displayName,
        @Nullable String avatarUrl,
        @Nullable String email
    ) {
        String normalizedName = displayName.isBlank() ? providerSubject : displayName.trim();
        return userAccountRepository.upsertOAuthUser(
            provider,
            providerSubject,
            normalizedName,
            avatarUrl,
            email
        );
    }

    @Override
    public @Nullable AuthenticatedUser findCurrentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return null;
        }
        if (authentication.getPrincipal() instanceof AppPrincipal principal) {
            AuthenticatedUser fresh = userAccountRepository.findById(principal.userId());
            return fresh != null ? fresh : principal.toAuthenticatedUser();
        }
        return null;
    }

    @Override
    public AuthenticatedUser requireCurrentUser() {
        AuthenticatedUser user = findCurrentUser();
        if (user == null) {
            throw new AccessDeniedException("Authentication required");
        }
        return user;
    }
}
