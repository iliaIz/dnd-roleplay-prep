package com.dndprep.identity.internal;

import com.dndprep.identity.AuthenticatedUser;
import com.dndprep.identity.CurrentUserProvider;
import com.dndprep.shared.config.AppProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.CookieClearingLogoutHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/auth", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Auth", description = "Authentication state and login providers")
public class AuthController {

    private final CurrentUserProvider currentUserProvider;
    private final ConfiguredOAuth2Clients oauth2Clients;
    private final AppProperties properties;
    private final SecurityContextLogoutHandler logoutHandler = new SecurityContextLogoutHandler();
    private final CookieClearingLogoutHandler cookieClearingHandler =
        new CookieClearingLogoutHandler("DNDPREP_SESSION");

    public AuthController(
        CurrentUserProvider currentUserProvider,
        ConfiguredOAuth2Clients oauth2Clients,
        AppProperties properties
    ) {
        this.currentUserProvider = currentUserProvider;
        this.oauth2Clients = oauth2Clients;
        this.properties = properties;
    }

    @GetMapping("/providers")
    @Operation(summary = "List enabled authentication methods", operationId = "getAuthProviders")
    @ApiResponse(responseCode = "200", description = "Enabled login methods")
    public AuthProvidersResponse getProviders() {
        return new AuthProvidersResponse(
            oauth2Clients.googleEnabled(),
            oauth2Clients.discordEnabled(),
            properties.auth().devLoginEnabled()
        );
    }

    @GetMapping("/me")
    @Operation(summary = "Get current authenticated user", operationId = "getCurrentUser")
    @ApiResponse(responseCode = "200", description = "Authenticated user profile")
    @ApiResponse(
        responseCode = "401",
        description = "Not authenticated",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class))
    )
    public CurrentUserResponse getCurrentUser() {
        AuthenticatedUser user = currentUserProvider.requireCurrentUser();
        return CurrentUserResponse.from(user);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Invalidate current session and clear cookie", operationId = "logout")
    @ApiResponse(responseCode = "204", description = "Session invalidated")
    public void logout(
        HttpServletRequest request,
        HttpServletResponse response,
        @Nullable Authentication authentication
    ) {
        logoutHandler.logout(request, response, authentication);
        cookieClearingHandler.logout(request, response, authentication);
    }
}
