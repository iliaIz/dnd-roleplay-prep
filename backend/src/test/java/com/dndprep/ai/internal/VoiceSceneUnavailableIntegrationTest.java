package com.dndprep.ai.internal;

import static com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger.AI_USAGE_LEDGER;
import static com.dndprep.shared.jooq.generated.prep.tables.PrepSessions.PREP_SESSIONS;
import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import com.dndprep.VoiceWsTestClient;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class VoiceSceneUnavailableIntegrationTest extends AbstractHttpIntegrationTest {

    private static final GeminiStubServer GEMINI = new GeminiStubServer();
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final String CAMPAIGNS = "/api/v1/campaigns";
    private static final String CHARACTER_CREATE = """
        {
          "name":"Alden",
          "archetype":"Chronicler",
          "coreIdentity":{"schemaVersion":1,"goal":"Keep the oath","wound":"Lost archive",
            "principles":["Truth"],"fears":[],"antiPatterns":["Bragging"]},
          "voiceProfile":{"schemaVersion":1,"pace":"Measured",
            "favoritePhrases":[],"verbalTics":[],"physicalHabits":[]},
          "sessionState":{"schemaVersion":1,"emotionalTone":"Resolved","activeHooks":[]}
        }
        """;

    @Autowired private DSLContext dsl;

    @DynamicPropertySource
    static void gemini(DynamicPropertyRegistry registry) {
        registry.add("app.gemini.base-url", GEMINI::liveHttpBaseUrl);
        registry.add("app.gemini.api-key", () -> "");
    }

    @BeforeEach
    void resetStub() {
        GEMINI.reset();
    }

    @AfterAll
    static void stopStub() {
        GEMINI.close();
    }

    @Test
    void returns503WithoutPrepSessionsOrUpstreamCallsAndKeepsExistingPathsWorking() throws Exception {
        Session owner = devLogin("voice_unavailable_owner");
        Session other = devLogin("voice_unavailable_other");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);

        JsonNode problem = post(owner, base + "/prep-sessions/live-scene/voice", null, 503);
        assertThat(problem.required("detail").asString()).isEqualTo("AI is not available");
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isZero();
        assertThat(dsl.fetchCount(PREP_SESSIONS, PREP_SESSIONS.CHARACTER_ID.eq(character))).isZero();
        assertThat(dsl.fetchCount(AI_USAGE_LEDGER)).isZero();
        assertNoUpstreamCalls();

        post(other, base + "/prep-sessions/live-scene/voice", null, 404);
        post(owner, characterBase(UUID.randomUUID(), character) + "/prep-sessions/live-scene/voice", null, 404);
        post(owner, characterBase(campaign, UUID.randomUUID()) + "/prep-sessions/live-scene/voice", null, 404);
        assertNoUpstreamCalls();

        JsonNode scene = post(owner, base + "/prep-sessions/live-scene",
            Map.of("turns", turns("PLAYER", "Реплика", "DIRECTOR", "Ответ")), 201);
        UUID sessionId = UUID.fromString(scene.required("id").asString());
        assertThat(scene.required("promptVersion").asString()).isEqualTo("post_scene_director_v1");
        assertThat(get(owner, base + "/prep-sessions/" + sessionId, 200).required("status").asString())
            .isEqualTo("ACTIVE");
        JsonNode blitzProblem = post(owner, base + "/prep-sessions/blitz", null, 503);
        assertThat(blitzProblem.required("detail").asString()).isEqualTo("AI is not available");
        assertThat(dsl.fetchCount(AI_USAGE_LEDGER)).isZero();
        assertNoUpstreamCalls();
    }

    @Test
    void rejectsVoiceSocketWithErrorWhenKeyDisappearsAfterSceneCreation() throws Exception {
        Session owner = devLogin("voice_key_gone_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        JsonNode scene = post(owner, base + "/prep-sessions/live-scene",
            Map.of("turns", turns("PLAYER", "Реплика", "DIRECTOR", "Ответ")), 201);
        UUID sessionId = UUID.fromString(scene.required("id").asString());
        dsl.update(PREP_SESSIONS)
            .set(PREP_SESSIONS.PROMPT_VERSION, "live_scene_v1")
            .set(PREP_SESSIONS.TRANSCRIPT, JSONB.valueOf("{\"schema_version\":1,\"turns\":[]}"))
            .where(PREP_SESSIONS.ID.eq(sessionId))
            .execute();

        try (VoiceWsTestClient client = VoiceWsTestClient.connect(
            serverPort(), sessionId.toString(), owner.sessionCookie(), VoiceWsTestClient.ALLOWED_ORIGIN
        )) {
            assertThat(client.nextStatus()).isEqualTo("error");
            assertThat(client.awaitClosed()).isEqualTo(1011);
        }

        assertNoUpstreamCalls();
        assertThat(dsl.fetchCount(AI_USAGE_LEDGER)).isZero();
        assertThat(get(owner, base + "/prep-sessions/" + sessionId, 200).required("status").asString())
            .isEqualTo("ACTIVE");
        assertThat(analysisPublications(sessionId)).isEmpty();
    }

    private void assertNoUpstreamCalls() {
        assertThat(GEMINI.liveHandshakeAttempts()).isEmpty();
        assertThat(GEMINI.liveConnectionCount()).isZero();
        assertThat(GEMINI.liveOpenConnectionCount()).isZero();
        assertThat(GEMINI.requestCount()).isZero();
    }

    private List<PublicationRow> analysisPublications(UUID sessionId) {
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

    private JsonNode call(Session user, HttpMethod method, String path, Object body, int expectedStatus) {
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
                assertThat(contentType).isNotNull();
                assertThat(contentType.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
            }
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return JSON.readTree(raw);
        });
    }

    private JsonNode get(Session user, String path, int expectedStatus) {
        return call(user, HttpMethod.GET, path, null, expectedStatus);
    }

    private JsonNode post(Session user, String path, Object body, int expectedStatus) {
        return call(user, HttpMethod.POST, path, body, expectedStatus);
    }

    private UUID createCampaign(Session user, String title) {
        return UUID.fromString(post(user, CAMPAIGNS, Map.of("title", title), 201).required("id").asString());
    }

    private UUID createCharacter(Session user, UUID campaignId) {
        return UUID.fromString(post(user, CAMPAIGNS + "/" + campaignId + "/characters", CHARACTER_CREATE, 201)
            .required("id").asString());
    }

    private static String characterBase(UUID campaignId, UUID characterId) {
        return "/api/v1/campaigns/" + campaignId + "/characters/" + characterId;
    }

    private static List<Map<String, String>> turns(String... roleAndContent) {
        List<Map<String, String>> turns = new java.util.ArrayList<>();
        for (int i = 0; i < roleAndContent.length; i += 2) {
            turns.add(Map.of("role", roleAndContent[i], "content", roleAndContent[i + 1]));
        }
        return turns;
    }

    private record PublicationRow(String status, Integer attempts, OffsetDateTime completionDate, String payload) {
    }
}
