package com.dndprep.identity.internal;

import com.dndprep.shared.config.AppProperties;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/**
 * Enforces strict Origin validation during WebSocket HTTP upgrade to prevent CSWSH.
 */
@Component
public class WebSocketOriginHandshakeInterceptor implements HandshakeInterceptor {

    private static final Logger log = LoggerFactory.getLogger(WebSocketOriginHandshakeInterceptor.class);

    private final Set<String> allowedOrigins;

    public WebSocketOriginHandshakeInterceptor(AppProperties properties) {
        this.allowedOrigins = properties.allowedOrigins().stream()
            .map(WebSocketOriginHandshakeInterceptor::normalizeOrigin)
            .filter(origin -> origin != null)
            .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean beforeHandshake(
        ServerHttpRequest request,
        ServerHttpResponse response,
        WebSocketHandler wsHandler,
        Map<String, Object> attributes
    ) {
        String rawOrigin = request.getHeaders().getFirst(HttpHeaders.ORIGIN);
        String normalized = normalizeOrigin(rawOrigin);
        if (normalized == null || !allowedOrigins.contains(normalized)) {
            log.warn("Rejected WebSocket handshake due to untrusted Origin: {}", rawOrigin);
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        return true;
    }

    @Override
    public void afterHandshake(
        ServerHttpRequest request,
        ServerHttpResponse response,
        WebSocketHandler wsHandler,
        @Nullable Exception exception
    ) {
        // No-op
    }

    static @Nullable String normalizeOrigin(@Nullable String origin) {
        if (origin == null || origin.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(origin.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            String scheme = uri.getScheme().toLowerCase();
            String host = uri.getHost().toLowerCase();
            int port = uri.getPort();
            return port > 0 ? scheme + "://" + host + ":" + port : scheme + "://" + host;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
