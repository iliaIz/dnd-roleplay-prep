package com.dndprep.ai.internal;

import static com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger.AI_USAGE_LEDGER;
import static com.dndprep.shared.jooq.generated.prep.tables.PrepSessions.PREP_SESSIONS;
import static com.dndprep.shared.jooq.generated.prep.tables.RoleplayChallenges.ROLEPLAY_CHALLENGES;
import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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

class Stage3UnavailableIntegrationTest extends AbstractHttpIntegrationTest {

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
        registry.add("app.gemini.base-url", GEMINI::baseUrl);
        registry.add("app.gemini.api-key", () -> "");
    }

    @BeforeEach
    void resetStub() {
        GEMINI.reset();
    }

    @AfterEach
    void noGeminiCalls() {
        assertThat(GEMINI.requestCount()).isZero();
    }

    @AfterAll
    static void stopStub() {
        GEMINI.close();
    }

    @Test
    void returns503WithoutLedgerRowsOrGeminiCallsAndKeepsReadPathsWorking() throws Exception {
        Session owner = devLogin("stage3_unavailable_owner");
        Session other = devLogin("stage3_unavailable_other");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);

        JsonNode scene = createLiveScene(owner, campaign, character, fixtureTurns());
        UUID sessionId = UUID.fromString(scene.required("id").asString());

        JsonNode blitzProblem = post(owner, base + "/prep-sessions/blitz", null, 503);
        assertThat(blitzProblem.required("detail").asString()).isEqualTo("AI is not available");
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isEqualTo(1);
        assertNoLedgerRows(owner, other);

        JsonNode challengesProblem = post(owner, base + "/challenges/generate", null, 503);
        assertThat(challengesProblem.required("detail").asString()).isEqualTo("AI is not available");
        assertThat(get(owner, base + "/challenges", 200).required("total").intValue()).isZero();
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isEqualTo(1);
        assertNoLedgerRows(owner, other);

        JsonNode analyzeProblem = post(owner, base + "/prep-sessions/" + sessionId + "/analyze", null, 503);
        assertThat(analyzeProblem.required("detail").asString()).isEqualTo("AI is not available");
        assertThat(get(owner, base + "/prep-sessions/" + sessionId, 200).required("status").asString())
            .isEqualTo("ACTIVE");
        assertThat(analysisPublications(sessionId)).isEmpty();
        assertNoLedgerRows(owner, other);

        JsonNode secondScene = createLiveScene(owner, campaign, character, fixtureTurns());
        UUID emptyId = UUID.fromString(secondScene.required("id").asString());
        dsl.update(PREP_SESSIONS)
            .set(PREP_SESSIONS.TRANSCRIPT, JSONB.valueOf("{\"schema_version\":1,\"turns\":[]}"))
            .where(PREP_SESSIONS.ID.eq(emptyId))
            .execute();
        JsonNode emptyProblem = post(owner, base + "/prep-sessions/" + emptyId + "/analyze", null, 400);
        assertThat(emptyProblem.required("detail").asString()).isEqualTo("Transcript is empty");
        assertThat(get(owner, base + "/prep-sessions/" + emptyId, 200).required("status").asString())
            .isEqualTo("ACTIVE");
        assertThat(analysisPublications(emptyId)).isEmpty();

        post(other, base + "/prep-sessions/" + sessionId + "/analyze", null, 404);
        post(owner, base + "/prep-sessions/" + UUID.randomUUID() + "/analyze", null, 404);
        assertThat(analysisPublications(sessionId)).isEmpty();
        assertNoLedgerRows(owner, other);

        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isEqualTo(2);
        assertThat(get(owner, base + "/prep-sessions/" + sessionId, 200).required("id").asString())
            .isEqualTo(sessionId.toString());

        JsonNode replaced = put(owner, base + "/prep-sessions/" + sessionId + "/transcript",
            Map.of("turns", turns("PLAYER", "Текст без ИИ", "DIRECTOR", "Ход сцены")), 200);
        assertThat(replaced.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(replaced.required("transcript").required("turns").size()).isEqualTo(2);

        UUID challengeId = UUID.randomUUID();
        dsl.insertInto(ROLEPLAY_CHALLENGES)
            .set(ROLEPLAY_CHALLENGES.ID, challengeId)
            .set(ROLEPLAY_CHALLENGES.CHARACTER_ID, character)
            .setNull(ROLEPLAY_CHALLENGES.SOURCE_SESSION_ID)
            .set(ROLEPLAY_CHALLENGES.TITLE, "Ручная задачка")
            .set(ROLEPLAY_CHALLENGES.TRIGGER_CUE, "Когда герой молчит")
            .set(ROLEPLAY_CHALLENGES.STATUS, "ACTIVE")
            .set(ROLEPLAY_CHALLENGES.CREATED_AT, OffsetDateTime.parse("2026-01-01T00:00:00Z"))
            .set(ROLEPLAY_CHALLENGES.UPDATED_AT, OffsetDateTime.parse("2026-01-01T00:00:00Z"))
            .execute();

        JsonNode list = get(owner, base + "/challenges", 200);
        assertThat(list.required("total").intValue()).isEqualTo(1);
        assertThat(list.required("items").get(0).required("id").asString()).isEqualTo(challengeId.toString());
        assertThat(get(owner, base + "/challenges?status=ACTIVE", 200).required("total").intValue()).isEqualTo(1);
        assertThat(get(owner, base + "/cheat-sheet", 200).required("activeChallenges").size()).isEqualTo(1);

        String challengePath = base + "/challenges/" + challengeId;
        JsonNode completed = put(owner, challengePath, Map.of("status", "COMPLETED"), 200);
        assertThat(completed.required("status").asString()).isEqualTo("COMPLETED");
        assertThat(get(owner, base + "/challenges?status=COMPLETED", 200).required("total").intValue()).isEqualTo(1);
        assertThat(get(owner, base + "/cheat-sheet", 200).required("activeChallenges").isEmpty()).isTrue();
        JsonNode reactivated = put(owner, challengePath, Map.of("status", "ACTIVE"), 200);
        assertThat(reactivated.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(get(owner, base + "/cheat-sheet", 200).required("activeChallenges").size()).isEqualTo(1);

        assertThat(get(owner, base + "/prep-sessions/" + sessionId, 200).required("status").asString())
            .isEqualTo("ACTIVE");
        assertThat(analysisPublications(sessionId)).isEmpty();
        assertNoLedgerRows(owner, other);
    }

    private void assertNoLedgerRows(Session owner, Session other) {
        assertThat(dsl.fetchCount(AI_USAGE_LEDGER, AI_USAGE_LEDGER.USER_ID.eq(owner.userId()))).isZero();
        assertThat(dsl.fetchCount(AI_USAGE_LEDGER, AI_USAGE_LEDGER.USER_ID.eq(other.userId()))).isZero();
        assertThat(dsl.fetchCount(AI_USAGE_LEDGER)).isZero();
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
            if (status >= 400) {
                MediaType contentType = response.getHeaders().getContentType();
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

    private JsonNode put(Session user, String path, Object body, int expectedStatus) {
        return call(user, HttpMethod.PUT, path, body, expectedStatus);
    }

    private UUID createCampaign(Session user, String title) {
        return UUID.fromString(post(user, CAMPAIGNS, Map.of("title", title), 201).required("id").asString());
    }

    private UUID createCharacter(Session user, UUID campaignId) {
        return UUID.fromString(post(user, CAMPAIGNS + "/" + campaignId + "/characters", CHARACTER_CREATE, 201)
            .required("id").asString());
    }

    private JsonNode createLiveScene(
        Session user, UUID campaignId, UUID characterId, List<Map<String, String>> turns
    ) {
        return post(user, characterBase(campaignId, characterId) + "/prep-sessions/live-scene",
            Map.of("turns", turns), 201);
    }

    private static String characterBase(UUID campaignId, UUID characterId) {
        return "/api/v1/campaigns/" + campaignId + "/characters/" + characterId;
    }

    private static List<Map<String, String>> fixtureTurns() throws Exception {
        JsonNode root = JSON.readTree(new String(
            new ClassPathResource("ai/transcripts/scene_valiant.json").getInputStream().readAllBytes(),
            StandardCharsets.UTF_8));
        List<Map<String, String>> turns = new ArrayList<>();
        for (JsonNode turn : root.required("turns")) {
            turns.add(Map.of(
                "role", turn.required("role").asString(),
                "content", turn.required("content").asString()
            ));
        }
        return turns;
    }

    private static List<Map<String, String>> turns(String... roleAndContent) {
        List<Map<String, String>> turns = new ArrayList<>();
        for (int i = 0; i < roleAndContent.length; i += 2) {
            turns.add(Map.of("role", roleAndContent[i], "content", roleAndContent[i + 1]));
        }
        return turns;
    }

    private record PublicationRow(String status, Integer attempts, OffsetDateTime completionDate, String payload) {
    }
}
