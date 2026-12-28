package com.dndprep.identity.internal;

import com.dndprep.identity.AuthenticatedUser;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

@Service
public class AppOidcUserService implements OAuth2UserService<OidcUserRequest, OidcUser> {

    private final OidcUserService delegate = new OidcUserService();
    private final UserProvisioningService provisioningService;

    public AppOidcUserService(UserProvisioningService provisioningService) {
        this.provisioningService = provisioningService;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest userRequest) throws OAuth2AuthenticationException {
        OidcUser oidcUser = delegate.loadUser(userRequest);
        String provider = userRequest.getClientRegistration().getRegistrationId().toUpperCase();

        String subject = Objects.toString(oidcUser.getSubject(), oidcUser.getName());
        String displayName = oidcUser.getFullName() != null && !oidcUser.getFullName().isBlank()
            ? oidcUser.getFullName()
            : (oidcUser.getEmail() != null ? oidcUser.getEmail() : subject);
        String avatarUrl = oidcUser.getPicture();
        String email = oidcUser.getEmail();

        AuthenticatedUser user = provisioningService.provisionExternalUser(
            provider,
            subject,
            displayName,
            avatarUrl,
            email
        );

        Map<String, Object> safeAttrs = new LinkedHashMap<>();
        safeAttrs.put("sub", subject);
        safeAttrs.put("displayName", user.displayName());
        return new AppOidcPrincipal(user, oidcUser.getIdToken(), oidcUser.getUserInfo(), safeAttrs);
    }
}
