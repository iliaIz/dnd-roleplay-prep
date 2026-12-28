package com.dndprep.identity.internal;

import com.dndprep.identity.AuthenticatedUser;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;

@Service
public class AppOAuth2UserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

    private final DefaultOAuth2UserService delegate = new DefaultOAuth2UserService();
    private final UserProvisioningService provisioningService;

    public AppOAuth2UserService(UserProvisioningService provisioningService) {
        this.provisioningService = provisioningService;
    }

    @Override
    public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
        OAuth2User oauth2User = delegate.loadUser(userRequest);
        String registrationId = userRequest.getClientRegistration().getRegistrationId().toUpperCase();
        Map<String, Object> attrs = oauth2User.getAttributes();

        String subject = Objects.toString(attrs.get("id"), oauth2User.getName());
        String displayName = resolveDisplayName(registrationId, attrs, subject);
        String avatarUrl = resolveAvatarUrl(registrationId, attrs, subject);
        String email = attrs.get("email") instanceof String s ? s : null;

        AuthenticatedUser user = provisioningService.provisionExternalUser(
            registrationId,
            subject,
            displayName,
            avatarUrl,
            email
        );

        Map<String, Object> safeAttrs = new LinkedHashMap<>();
        safeAttrs.put("sub", subject);
        safeAttrs.put("displayName", user.displayName());
        return new AppOAuth2Principal(user, safeAttrs);
    }

    private static String resolveDisplayName(String provider, Map<String, Object> attrs, String fallback) {
        if ("DISCORD".equals(provider)) {
            Object globalName = attrs.get("global_name");
            if (globalName instanceof String s && !s.isBlank()) {
                return s;
            }
            Object username = attrs.get("username");
            if (username instanceof String s && !s.isBlank()) {
                return s;
            }
        }
        Object name = attrs.get("name");
        return name instanceof String s && !s.isBlank() ? s : fallback;
    }

    private static @Nullable String resolveAvatarUrl(
        String provider,
        Map<String, Object> attrs,
        String subject
    ) {
        if ("DISCORD".equals(provider) && attrs.get("avatar") instanceof String hash && !hash.isBlank()) {
            return "https://cdn.discordapp.com/avatars/" + subject + "/" + hash + ".png";
        }
        return attrs.get("picture") instanceof String pic && !pic.isBlank() ? pic : null;
    }
}
