package com.dndprep.shared.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app")
public record AppProperties(
    String publicBaseUrl,
    List<String> allowedOrigins,
    AuthProperties auth,
    OAuth2Properties oauth2,
    GeminiProperties gemini
) {

    public record AuthProperties(boolean devLoginEnabled) {
    }

    public record OAuth2Properties(
        ProviderProperties google,
        ProviderProperties discord
    ) {

        public record ProviderProperties(String clientId, String clientSecret) {
            public boolean isConfigured() {
                return clientId != null && !clientId.isBlank()
                    && clientSecret != null && !clientSecret.isBlank();
            }
        }
    }

    public record GeminiProperties(String apiKey, String apiVersion, String baseUrl) {
    }
}
