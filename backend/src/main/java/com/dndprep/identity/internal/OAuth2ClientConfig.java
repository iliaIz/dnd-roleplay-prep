package com.dndprep.identity.internal;

import com.dndprep.shared.config.AppProperties;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

@Configuration(proxyBeanMethods = false)
public class OAuth2ClientConfig {

    @Bean
    public ConfiguredOAuth2Clients configuredOAuth2Clients(AppProperties properties) {
        List<ClientRegistration> registrations = new ArrayList<>();
        boolean googleEnabled = false;
        boolean discordEnabled = false;

        AppProperties.OAuth2Properties.ProviderProperties google = properties.oauth2().google();
        if (google != null && google.isConfigured()) {
            registrations.add(CommonOAuth2Provider.GOOGLE.getBuilder("google")
                .clientId(google.clientId())
                .clientSecret(google.clientSecret())
                .build());
            googleEnabled = true;
        }

        AppProperties.OAuth2Properties.ProviderProperties discord = properties.oauth2().discord();
        if (discord != null && discord.isConfigured()) {
            registrations.add(ClientRegistration.withRegistrationId("discord")
                .clientId(discord.clientId())
                .clientSecret(discord.clientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("identify", "email")
                .authorizationUri("https://discord.com/api/oauth2/authorize")
                .tokenUri("https://discord.com/api/oauth2/token")
                .userInfoUri("https://discord.com/api/users/@me")
                .userNameAttributeName("id")
                .clientName("Discord")
                .build());
            discordEnabled = true;
        }

        ClientRegistrationRepository repo = registrations.isEmpty()
            ? null
            : new InMemoryClientRegistrationRepository(registrations);
        return new ConfiguredOAuth2Clients(repo, googleEnabled, discordEnabled);
    }
}
