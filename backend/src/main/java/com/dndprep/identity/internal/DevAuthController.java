package com.dndprep.identity.internal;

import com.dndprep.identity.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/auth", produces = MediaType.APPLICATION_JSON_VALUE)
@ConditionalOnProperty(name = "app.auth.dev-login-enabled", havingValue = "true")
@Tag(name = "Auth", description = "Authentication state and login providers")
public class DevAuthController {

    private final UserProvisioningService provisioningService;
    private final SecurityContextRepository securityContextRepository;
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;

    public DevAuthController(
        UserProvisioningService provisioningService,
        SecurityContextRepository securityContextRepository,
        SessionAuthenticationStrategy sessionAuthenticationStrategy
    ) {
        this.provisioningService = provisioningService;
        this.securityContextRepository = securityContextRepository;
        this.sessionAuthenticationStrategy = sessionAuthenticationStrategy;
    }

    @PostMapping("/dev-login")
    @Operation(summary = "Sign in with a local dev profile", operationId = "devLogin")
    @ApiResponse(responseCode = "200", description = "Authenticated session created")
    @ApiResponse(
        responseCode = "400",
        description = "Invalid request payload",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class))
    )
    public CurrentUserResponse devLogin(
        @Valid @RequestBody DevLoginRequest body,
        HttpServletRequest request,
        HttpServletResponse response
    ) {
        String displayName = (body.displayName() != null && !body.displayName().isBlank())
            ? body.displayName().trim()
            : body.username();

        AuthenticatedUser user = provisioningService.provisionExternalUser(
            "DEV",
            body.username().trim(),
            displayName,
            null,
            null
        );

        AppOAuth2Principal principal = new AppOAuth2Principal(
            user,
            Map.of("sub", body.username().trim(), "displayName", user.displayName())
        );
        OAuth2AuthenticationToken authentication = new OAuth2AuthenticationToken(
            principal,
            principal.getAuthorities(),
            "dev"
        );

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        sessionAuthenticationStrategy.onAuthentication(authentication, request, response);
        HttpSession session = request.getSession(true);
        // Explicit write guarantees the session is persisted even when the response wrapper defers commits.
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        securityContextRepository.saveContext(context, request, response);

        return CurrentUserResponse.from(user);
    }
}
