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
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

public final class AppOidcPrincipal implements OidcUser, AppPrincipal {

    @Serial
    private static final long serialVersionUID = 1L;

    private final UUID userId;
    private final String displayName;
    private final @Nullable String avatarUrl;
    private final String role;
    private final OidcIdToken idToken;
    private final @Nullable OidcUserInfo userInfo;
    private final Map<String, Object> attributes;
    private final List<SimpleGrantedAuthority> authorities;

    public AppOidcPrincipal(
        AuthenticatedUser user,
        OidcIdToken idToken,
        @Nullable OidcUserInfo userInfo,
        Map<String, Object> attributes
    ) {
        this.userId = user.userId();
        this.displayName = user.displayName();
        this.avatarUrl = user.avatarUrl();
        this.role = user.role();
        this.idToken = idToken;
        this.userInfo = userInfo;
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
    public Map<String, Object> getClaims() {
        return idToken.getClaims();
    }

    @Override
    public @Nullable OidcUserInfo getUserInfo() {
        return userInfo;
    }

    @Override
    public OidcIdToken getIdToken() {
        return idToken;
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
