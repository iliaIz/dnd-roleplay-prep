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
        var response = http.get().uri("/api/v1/auth/providers").retrieve().toBodilessEntity();
        return cookieValue(response.getHeaders(), "XSRF-TOKEN");
    }

    protected Session devLogin(String username) {
        String csrf = fetchCsrfToken();
        var response = jsonWithCsrf(csrf, HttpMethod.POST, "/api/v1/auth/dev-login")
            .body(Map.of("username", username))
            .retrieve().toEntity(JsonNode.class);
        UUID userId = UUID.fromString(response.getBody().required("id").asString());
        return new Session(userId, cookieValue(response.getHeaders(), "DNDPREP_SESSION"), csrf);
    }

    protected RestClient.RequestBodySpec json(Session session, HttpMethod method, String path, Object... variables) {
        return jsonWithCsrf(session.csrfToken(), method, path, variables)
            .cookie("DNDPREP_SESSION", session.sessionCookie());
    }

    private RestClient.RequestBodySpec jsonWithCsrf(String csrf, HttpMethod method, String path, Object... variables) {
        var request = http.method(method).uri(path, variables).cookie("XSRF-TOKEN", csrf);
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

    protected record Session(UUID userId, String sessionCookie, String csrfToken) {
    }
}
