package com.dndprep.ai.internal;

import static com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger.AI_USAGE_LEDGER;
import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import com.dndprep.VoiceWsTestClient;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.WebSocketHandshakeException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

abstract class AbstractVoiceIntegrationTest extends AbstractHttpIntegrationTest {

    protected static final GeminiStubServer GEMINI = new GeminiStubServer();
    protected static final JsonMapper JSON = JsonMapper.shared();
    protected static final String CAMPAIGNS = "/api/v1/campaigns";
    protected static final String CHARACTER_CREATE = """
        {
          "name":"Alden",
          "archetype":"Chronicler",
          "coreIdentity":{"schemaVersion":1,"goal":"Keep the oath","wound":"Lost archive",
            "principles":["Truth","Mercy"],"fears":["Ash"],"antiPatterns":["Bragging"]},
          "voiceProfile":{"schemaVersion":1,"pace":"Measured",
            "favoritePhrases":["Let us recall"],"verbalTics":["Indeed"],"physicalHabits":["Taps ring"]},
          "sessionState":{"schemaVersion":1,"emotionalTone":"Resolved","activeHooks":["Lantern","Seal"]}
        }
        """;

    @Autowired protected DSLContext dsl;

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(GEMINI::close));
    }

    @DynamicPropertySource
    static void gemini(DynamicPropertyRegistry registry) {
        registry.add("app.gemini.base-url", GEMINI::liveHttpBaseUrl);
        registry.add("app.gemini.api-key", () -> "test-gemini-key");
    }

    @BeforeEach
    void resetVoiceStub() {
        GEMINI.reset();
    }

    protected JsonNode call(Session user, HttpMethod method, String path, Object body, int expectedStatus) {
        RestClient.RequestBodySpec spec = json(user, method, path);
        if (body != null) {
            spec = spec.body(body);
        }
        return spec.exchange((request, response) -> {
            int status = response.getStatusCode().value();
            InputStream responseBody = response.getBody();
            String raw = responseBody == null
                ? null
                : new String(responseBody.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(status)
                .as("%s %s -> %s", request.getMethod(), request.getURI(), raw)
                .isEqualTo(expectedStatus);
            MediaType contentType = response.getHeaders().getContentType();
            if (status >= 400) {
                assertThat(contentType).as("problem content type for %s", request.getURI()).isNotNull();
                assertThat(contentType.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
            }
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return JSON.readTree(raw);
        });
    }

    protected JsonNode get(Session user, String path, int expectedStatus) {
        return call(user, HttpMethod.GET, path, null, expectedStatus);
    }

    protected JsonNode post(Session user, String path, Object body, int expectedStatus) {
        return call(user, HttpMethod.POST, path, body, expectedStatus);
    }

    protected JsonNode put(Session user, String path, Object body, int expectedStatus) {
        return call(user, HttpMethod.PUT, path, body, expectedStatus);
    }

    protected UUID createCampaign(Session user, String title) {
        return UUID.fromString(post(user, CAMPAIGNS, Map.of("title", title), 201).required("id").asString());
    }

    protected UUID createCharacter(Session user, UUID campaignId) {
        return UUID.fromString(post(user, CAMPAIGNS + "/" + campaignId + "/characters", CHARACTER_CREATE, 201)
            .required("id").asString());
    }

    protected JsonNode createVoiceScene(Session user, UUID campaignId, UUID characterId) {
        return post(user, characterBase(campaignId, characterId) + "/prep-sessions/live-scene/voice", null, 201);
    }

    protected JsonNode createTextScene(
        Session user, UUID campaignId, UUID characterId, List<Map<String, String>> turns
    ) {
        return post(user, characterBase(campaignId, characterId) + "/prep-sessions/live-scene",
            Map.of("turns", turns), 201);
    }

    protected static String characterBase(UUID campaignId, UUID characterId) {
        return "/api/v1/campaigns/" + campaignId + "/characters/" + characterId;
    }

    protected static List<Map<String, String>> fixtureTurns() throws IOException {
        JsonNode root = JSON.readTree(fixture("scene_valiant.json"));
        List<Map<String, String>> turns = new ArrayList<>();
        for (JsonNode turn : root.required("turns")) {
            turns.add(Map.of(
                "role", turn.required("role").asString(),
                "content", turn.required("content").asString()
            ));
        }
        return turns;
    }

    protected static List<Map<String, String>> turns(String... roleAndContent) {
        List<Map<String, String>> turns = new ArrayList<>();
        for (int i = 0; i < roleAndContent.length; i += 2) {
            turns.add(Map.of("role", roleAndContent[i], "content", roleAndContent[i + 1]));
        }
        return turns;
    }

    protected static String fixture(String name) throws IOException {
        return new String(new ClassPathResource("ai/transcripts/" + name).getInputStream().readAllBytes(),
            StandardCharsets.UTF_8);
    }

    protected List<AiUsageLedgerRecord> ledgerRows(Session user, String operation) {
        return dsl.selectFrom(AI_USAGE_LEDGER)
            .where(AI_USAGE_LEDGER.USER_ID.eq(user.userId()))
            .and(AI_USAGE_LEDGER.OPERATION_TYPE.eq(operation))
            .orderBy(AI_USAGE_LEDGER.CREATED_AT, AI_USAGE_LEDGER.ID)
            .fetch();
    }

    protected int ledgerCount(Session user, String operation) {
        return dsl.fetchCount(AI_USAGE_LEDGER,
            AI_USAGE_LEDGER.USER_ID.eq(user.userId())
                .and(AI_USAGE_LEDGER.OPERATION_TYPE.eq(operation)));
    }

    protected static JsonNode metadata(AiUsageLedgerRecord row) {
        return JSON.readTree(row.getMetadata().data());
    }

    protected List<PublicationRow> analysisPublications(UUID sessionId) {
        var payload = DSL.field(DSL.name("serialized_event"), String.class);
        return dsl.select(
                DSL.field(DSL.name("status"), String.class),
                DSL.field(DSL.name("completion_attempts"), Integer.class),
                DSL.field(DSL.name("completion_date"), OffsetDateTime.class),
                payload)
            .from(DSL.table(DSL.name("public", "event_publication")))
            .where(DSL.field(DSL.name("event_type"), String.class)
                .eq("com.dndprep.prep.PrepSessionAnalysisRequested"))
            .and(payload.contains(sessionId.toString()))
            .fetch(r -> new PublicationRow(r.value1(), r.value2(), r.value3(), r.value4()))
            .stream()
            .filter(row -> JSON.readTree(row.payload()).required("sessionId").asString()
                .equals(sessionId.toString()))
            .toList();
    }

    protected VoiceWsTestClient connectVoice(Session user, UUID sessionId) throws Exception {
        return VoiceWsTestClient.connect(
            serverPort(),
            sessionId.toString(),
            user.sessionCookie(),
            VoiceWsTestClient.ALLOWED_ORIGIN
        );
    }

    protected VoiceWsTestClient connectVoiceEventually(Session user, UUID sessionId) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Exception last = null;
        while (System.nanoTime() < deadline) {
            try {
                return connectVoice(user, sessionId);
            } catch (WebSocketHandshakeException ex) {
                if (ex.getResponse().statusCode() != 409) {
                    throw ex;
                }
                last = ex;
                Thread.sleep(50);
            }
        }
        if (last != null) {
            throw last;
        }
        throw new AssertionError("Timed out connecting voice WebSocket");
    }

    protected static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for " + description, ex);
            }
        }
        if (!condition.getAsBoolean()) {
            throw new AssertionError("Timed out waiting for " + description);
        }
    }

    protected record PublicationRow(String status, Integer attempts, OffsetDateTime completionDate, String payload) {
    }
}
