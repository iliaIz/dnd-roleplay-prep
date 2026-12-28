package com.dndprep.identity.internal;

import com.dndprep.shared.config.AppProperties;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    public SessionAuthenticationStrategy sessionAuthenticationStrategy() {
        return new ChangeSessionIdAuthenticationStrategy();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
        HttpSecurity http,
        AppProperties properties,
        ConfiguredOAuth2Clients oauth2Clients,
        AppOAuth2UserService oauth2UserService,
        AppOidcUserService oidcUserService,
        SecurityContextRepository securityContextRepository
    ) throws Exception {
        http
            .cors(Customizer.withDefaults())
            .csrf(CsrfConfigurer::spa)
            .addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class)
            .securityContext(ctx -> ctx.securityContextRepository(securityContextRepository))
            .authorizeHttpRequests(auth -> {
                auth.requestMatchers("/actuator/health/**", "/actuator/info").permitAll();
                auth.requestMatchers(HttpMethod.GET, "/api/v1/auth/providers").permitAll();
                auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/logout").permitAll();
                auth.requestMatchers("/oauth2/**", "/login/oauth2/**").permitAll();
                auth.requestMatchers("/api/v1/openapi.json", "/api/v1/docs/**", "/swagger-ui/**").permitAll();
                if (properties.auth().devLoginEnabled()) {
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/dev-login").permitAll();
                }
                auth.anyRequest().authenticated();
            })
            .exceptionHandling(ex -> ex.authenticationEntryPoint(jsonUnauthorizedEntryPoint()))
            .logout(logout -> logout.disable());

        if (oauth2Clients.hasAnyProvider() && oauth2Clients.repository() != null) {
            http.oauth2Login(oauth2 -> oauth2
                .clientRegistrationRepository(oauth2Clients.repository())
                .userInfoEndpoint(userInfo -> userInfo
                    .userService(oauth2UserService)
                    .oidcUserService(oidcUserService))
                .defaultSuccessUrl(properties.publicBaseUrl() + "/", true)
                .failureUrl(properties.publicBaseUrl() + "/login?error=oauth2"));
        }

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(AppProperties properties) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(properties.allowedOrigins());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    private static AuthenticationEntryPoint jsonUnauthorizedEntryPoint() {
        return (request, response, authException) -> {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getWriter().write(
                "{\"title\":\"Unauthorized\",\"status\":401,\"detail\":\"Authentication required\"}"
            );
        };
    }
}
