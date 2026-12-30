package com.dndprep;

import java.net.HttpCookie;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/** Real HTTP sessions for domain tests. Call devLogin with distinct handles for independent owners. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractHttpIntegrationTest extends AbstractIntegrationTest {

    @LocalServerPort
    private int port;

    protected RestClient http;

    @BeforeEach
    void setUpHttpClient() {
        http = RestClient.create("http://127.0.0.1:" + port);
    }

    protected int serverPort() {
        return port;
    }

    protected String fetchCsrfToken() {
        return fetchCsrfToken(null);
    }

    private String fetchCsrfToken(String clientIp) {
        var request = http.get().uri("/api/v1/auth/providers");
        if (clientIp != null) {
            request = request.header("X-Forwarded-For", clientIp);
        }
        var response = request.retrieve().toBodilessEntity();
        return cookieValue(response.getHeaders(), "XSRF-TOKEN");
    }

    /**
     * The auth rate limiter keeps one bucket per client IP. Each distinct owner gets a unique
     * synthetic forwarded IP so the full suite does not exhaust the shared 20/min auth bucket.
     */
    private static String syntheticClientIp(String username) {
        int hash = username.hashCode();
        return "198.51." + ((hash >> 8) & 0xFF) + "." + (hash & 0xFF);
    }

    protected Session devLogin(String username) {
        String clientIp = syntheticClientIp(username);
        String csrf = fetchCsrfToken(clientIp);
        var response = jsonWithCsrf(csrf, clientIp, HttpMethod.POST, "/api/v1/auth/dev-login")
            .body(Map.of("username", username))
            .retrieve().toEntity(JsonNode.class);
        UUID userId = UUID.fromString(response.getBody().required("id").asString());
        return new Session(userId, cookieValue(response.getHeaders(), "DNDPREP_SESSION"), csrf, clientIp);
    }

    protected RestClient.RequestBodySpec json(Session session, HttpMethod method, String path, Object... variables) {
        return jsonWithCsrf(session.csrfToken(), session.clientIp(), method, path, variables)
            .cookie("DNDPREP_SESSION", session.sessionCookie());
    }

    private RestClient.RequestBodySpec jsonWithCsrf(
        String csrf, String clientIp, HttpMethod method, String path, Object... variables
    ) {
        var request = http.method(method).uri(path, variables).cookie("XSRF-TOKEN", csrf);
        if (clientIp != null) {
            request = request.header("X-Forwarded-For", clientIp);
        }
        if (!HttpMethod.GET.equals(method)) {
            request.header("X-XSRF-TOKEN", csrf).contentType(MediaType.APPLICATION_JSON);
        }
        return request;
    }

    protected static String cookieValue(HttpHeaders headers, String name) {
        return headers.getOrEmpty(HttpHeaders.SET_COOKIE).stream()
            .flatMap(header -> HttpCookie.parse(header).stream())
            .filter(cookie -> cookie.getName().equals(name) && !cookie.getValue().isBlank())
            .map(HttpCookie::getValue)
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing cookie: " + name));
    }

    protected record Session(UUID userId, String sessionCookie, String csrfToken, String clientIp) {
    }
}
