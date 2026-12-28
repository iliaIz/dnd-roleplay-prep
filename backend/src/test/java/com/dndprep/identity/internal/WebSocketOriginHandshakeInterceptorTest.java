package com.dndprep.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.shared.config.AppProperties;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class WebSocketOriginHandshakeInterceptorTest {

    private final WebSocketOriginHandshakeInterceptor interceptor = new WebSocketOriginHandshakeInterceptor(
        new AppProperties(
            "http://localhost:5173",
            List.of("http://localhost:5173", "https://app.example.com"),
            new AppProperties.AuthProperties(true),
            null,
            null
        )
    );

    @Test
    void acceptsConfiguredOrigin() {
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        boolean allowed = interceptor.beforeHandshake(
            requestWithOrigin("https://app.example.com"),
            response(servletResponse),
            null,
            new HashMap<>()
        );

        assertThat(allowed).isTrue();
    }

    @Test
    void rejectsUnknownOriginWithForbidden() {
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        boolean allowed = interceptor.beforeHandshake(
            requestWithOrigin("https://evil.example.com"),
            response(servletResponse),
            null,
            new HashMap<>()
        );

        assertThat(allowed).isFalse();
        assertThat(servletResponse.getStatus()).isEqualTo(403);
    }

    @Test
    void rejectsMissingOriginWithForbidden() {
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        boolean allowed = interceptor.beforeHandshake(
            requestWithOrigin(null),
            response(servletResponse),
            null,
            new HashMap<>()
        );

        assertThat(allowed).isFalse();
        assertThat(servletResponse.getStatus()).isEqualTo(403);
    }

    private static ServerHttpRequest requestWithOrigin(String origin) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws/audio");
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        return new ServletServerHttpRequest(request);
    }

    private static ServerHttpResponse response(MockHttpServletResponse servletResponse) {
        return new ServletServerHttpResponse(servletResponse);
    }
}
