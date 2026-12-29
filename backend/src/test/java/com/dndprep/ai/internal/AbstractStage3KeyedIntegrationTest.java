package com.dndprep.ai.internal;

import static com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger.AI_USAGE_LEDGER;
import static com.dndprep.shared.jooq.generated.prep.tables.PrepSessions.PREP_SESSIONS;
import static com.dndprep.shared.jooq.generated.prep.tables.RoleplayChallenges.ROLEPLAY_CHALLENGES;
import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import com.dndprep.prep.RoleplayChallengeStatus;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jooq.DSLContext;
import org.jooq.JSONB;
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

abstract class AbstractStage3KeyedIntegrationTest extends AbstractHttpIntegrationTest {

    protected static final GeminiStubServer GEMINI = new GeminiStubServer();
    protected static final String CAMPAIGNS = "/api/v1/campaigns";
    protected static final String BLITZ_START = "{\"reply\":\"Кто ты, путник?\",\"complete\":false,\"anchors\":[]}";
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

    protected static final JsonMapper JSON = JsonMapper.shared();

    @Autowired protected DSLContext dsl;

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(GEMINI::close));
    }

    @DynamicPropertySource
    static void gemini(DynamicPropertyRegistry registry) {
        registry.add("app.gemini.base-url", GEMINI::baseUrl);
        registry.add("app.gemini.api-key", () -> "test-gemini-key");
    }

    @BeforeEach
    void resetStub() {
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
        var response = post(user, CAMPAIGNS, Map.of("title", title), 201);
        return UUID.fromString(response.required("id").asString());
    }

    protected UUID createCharacter(Session user, UUID campaignId) {
        var response = post(user, CAMPAIGNS + "/" + campaignId + "/characters", CHARACTER_CREATE, 201);
        return UUID.fromString(response.required("id").asString());
    }

    protected UUID createLore(Session user, UUID campaignId, String title, String content, boolean pinned) {
        var response = post(user, CAMPAIGNS + "/" + campaignId + "/lore", Map.of(
            "entryType", "LOCATION",
            "title", title,
            "content", content,
            "pinned", pinned
        ), 201);
        return UUID.fromString(response.required("id").asString());
    }

    protected JsonNode createLiveScene(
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

    protected static String blitzReply(String reply, boolean complete, List<String> anchors) {
        return JSON.writeValueAsString(Map.of("reply", reply, "complete", complete, "anchors", anchors));
    }

    protected List<GeminiStubServer.Request> generateRequests() {
        return GEMINI.requests().stream().filter(GeminiStubServer.Request::isGenerateContent).toList();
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

    protected static JsonNode jsonb(String data) {
        return JSON.readTree(data);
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

    protected PublicationRow analysisPublication(UUID sessionId) {
        List<PublicationRow> rows = analysisPublications(sessionId);
        return rows.isEmpty() ? null : rows.getLast();
    }

    protected static OffsetDateTime timestamp(String value) {
        return OffsetDateTime.parse(value);
    }

    protected UUID insertChallenge(
        UUID characterId,
        String title,
        RoleplayChallengeStatus status,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
    ) {
        UUID id = UUID.randomUUID();
        dsl.insertInto(ROLEPLAY_CHALLENGES)
            .set(ROLEPLAY_CHALLENGES.ID, id)
            .set(ROLEPLAY_CHALLENGES.CHARACTER_ID, characterId)
            .setNull(ROLEPLAY_CHALLENGES.SOURCE_SESSION_ID)
            .set(ROLEPLAY_CHALLENGES.TITLE, title)
            .set(ROLEPLAY_CHALLENGES.TRIGGER_CUE, "Крючок для " + title)
            .set(ROLEPLAY_CHALLENGES.STATUS, status.name())
            .set(ROLEPLAY_CHALLENGES.CREATED_AT, createdAt)
            .set(ROLEPLAY_CHALLENGES.UPDATED_AT, updatedAt)
            .execute();
        return id;
    }

    protected void setTranscriptEmpty(UUID sessionId) {
        dsl.update(PREP_SESSIONS)
            .set(PREP_SESSIONS.TRANSCRIPT, JSONB.valueOf("{\"schema_version\":1,\"turns\":[]}"))
            .where(PREP_SESSIONS.ID.eq(sessionId))
            .execute();
    }

    protected static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for " + description, ex);
            }
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    protected record PublicationRow(String status, Integer attempts, OffsetDateTime completionDate, String payload) {
    }
}
