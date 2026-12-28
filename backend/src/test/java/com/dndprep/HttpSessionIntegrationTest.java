package com.dndprep;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import com.dndprep.shared.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.JsonNode;

@TestPropertySource(properties = {"GEMINI_BASE_URL=http://127.0.0.1:12345", "GEMINI_API_KEY=ignored"})
class HttpSessionIntegrationTest extends AbstractHttpIntegrationTest {

    @Test
    void testProfileBindsGeminiEndpointButIgnoresExternalKey(@Autowired AppProperties properties) {
        assertThat(properties.gemini().baseUrl()).isEqualTo("http://127.0.0.1:12345");
        assertThat(properties.gemini().apiKey()).isEmpty();
    }

    @Test
    void devLoginsHaveIndependentSessionsAndCsrfCookies() {
        Session first = devLogin("owner_one");
        Session second = devLogin("owner_two");
        assertThat(first.userId()).isNotEqualTo(second.userId());
        assertThat(first.sessionCookie()).isNotEqualTo(second.sessionCookie());
        assertThat(first.csrfToken()).isNotEqualTo(second.csrfToken());
        assertCurrentUser(first);

        assertThatThrownBy(() -> json(first, POST, "/api/v1/auth/logout")
            .headers(headers -> headers.set("X-XSRF-TOKEN", second.csrfToken()))
            .retrieve().toBodilessEntity())
            .isInstanceOf(HttpClientErrorException.Forbidden.class);

        var logout = json(first, POST, "/api/v1/auth/logout").retrieve().toBodilessEntity();
        assertThat(logout.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThatThrownBy(() -> json(first, GET, "/api/v1/auth/me").retrieve().toBodilessEntity())
            .isInstanceOf(HttpClientErrorException.Unauthorized.class);
        assertCurrentUser(second);
    }

    private void assertCurrentUser(Session session) {
        var me = json(session, GET, "/api/v1/auth/me").retrieve().body(JsonNode.class);
        assertThat(me.required("id").asString()).isEqualTo(session.userId().toString());
    }
}
