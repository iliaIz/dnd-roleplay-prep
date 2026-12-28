package com.dndprep.identity.internal;

import com.dndprep.identity.AuthenticatedUser;
import java.io.Serial;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.user.OAuth2User;

public final class AppOAuth2Principal implements OAuth2User, AppPrincipal {

    @Serial
    private static final long serialVersionUID = 1L;

    private final UUID userId;
    private final String displayName;
    private final @Nullable String avatarUrl;
    private final String role;
    private final Map<String, Object> attributes;
    private final List<SimpleGrantedAuthority> authorities;

    public AppOAuth2Principal(AuthenticatedUser user, Map<String, Object> attributes) {
        this.userId = user.userId();
        this.displayName = user.displayName();
        this.avatarUrl = user.avatarUrl();
        this.role = user.role();
        this.attributes = Map.copyOf(attributes);
        this.authorities = List.of(new SimpleGrantedAuthority("ROLE_" + user.role()));
    }

    @Override
    public UUID userId() {
        return userId;
    }

    @Override
    public AuthenticatedUser toAuthenticatedUser() {
        return new AuthenticatedUser(userId, displayName, avatarUrl, role);
    }

    @Override
    public Map<String, Object> getAttributes() {
        return attributes;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public String getName() {
        return userId.toString();
    }
}
