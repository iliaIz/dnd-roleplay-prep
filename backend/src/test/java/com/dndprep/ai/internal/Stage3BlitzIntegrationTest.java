package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

@TestPropertySource(properties = "test.stage3.context=blitz")
class Stage3BlitzIntegrationTest extends AbstractStage3KeyedIntegrationTest {

    private static final String OP = "BLITZ";
    private static final String MODEL = "gemini-2.5-flash";
    private static final String PROMPT_VERSION = "blitz_v1";

    @Test
    void startsBlitzWithPinnedContextAndCompletesAfterFiveAnswers() throws Exception {
        Session owner = devLogin("stage3_blitz_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        UUID pinned = createLore(owner, campaign, "Архив", "Архив хранит клятву стражи.", true);
        String base = characterBase(campaign, character);

        GEMINI.enqueueText(BLITZ_START);
        GEMINI.enqueueText(blitzReply("Ранний вопрос?", true, List.of("Ранний якорь")));
        GEMINI.enqueueText(blitzReply("Второй вопрос?", false, List.of()));
        GEMINI.enqueueText(blitzReply("Третий вопрос?", false, List.of()));
        GEMINI.enqueueText(blitzReply("Четвёртый вопрос?", false, List.of()));
        GEMINI.enqueueText(blitzReply("Финал?", true, List.of("Якорь 1", "Якорь 2")));

        JsonNode started = post(owner, base + "/prep-sessions/blitz", null, 201);
        UUID sessionId = UUID.fromString(started.required("id").asString());
        assertThat(started.required("characterId").asString()).isEqualTo(character.toString());
        assertThat(started.required("mode").asString()).isEqualTo("BLITZ");
        assertThat(started.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(started.required("promptVersion").asString()).isEqualTo(PROMPT_VERSION);
        assertThat(started.required("attachedLoreIds").valueStream().map(JsonNode::asString).toList())
            .containsExactly(pinned.toString());
        assertThat(started.required("sessionAnchors").required("schemaVersion").asInt()).isOne();
        assertThat(started.required("sessionAnchors").required("anchors").isEmpty()).isTrue();
        assertThat(started.required("coachFeedback").isNull()).isTrue();
        assertThat(started.required("completedAt").isNull()).isTrue();
        assertThat(started.required("transcript").required("schemaVersion").asInt()).isOne();
        JsonNode initialTurns = started.required("transcript").required("turns");
        assertThat(initialTurns.size()).isEqualTo(1);
        assertThat(initialTurns.get(0).required("role").asString()).isEqualTo("DIRECTOR");
        assertThat(initialTurns.get(0).required("content").asString()).isEqualTo("Кто ты, путник?");
        assertThat(initialTurns.get(0).has("createdAt")).isTrue();
        assertThat(started.has("ownerId")).isFalse();

        String turnsPath = base + "/prep-sessions/" + sessionId + "/blitz/turns";
        for (int i = 1; i <= 4; i++) {
            JsonNode updated = post(owner, turnsPath, Map.of("content", "Ответ " + i), 200);
            assertThat(updated.required("status").asString()).as("answer %s", i).isEqualTo("ACTIVE");
            assertThat(updated.required("transcript").required("turns").size()).isEqualTo(1 + 2 * i);
            assertThat(updated.required("completedAt").isNull()).isTrue();
            assertThat(updated.required("sessionAnchors").required("anchors").isEmpty()).isTrue();
        }

        JsonNode completed = post(owner, turnsPath, Map.of("content", "Ответ 5"), 200);
        assertThat(completed.required("status").asString()).isEqualTo("COMPLETED");
        assertThat(completed.required("completedAt").isNull()).isFalse();
        assertThat(completed.required("coachFeedback").isNull()).isTrue();
        JsonNode anchors = completed.required("sessionAnchors");
        assertThat(anchors.required("schemaVersion").asInt()).isOne();
        assertThat(anchors.required("anchors").valueStream().map(JsonNode::asString).toList())
            .containsExactly("Якорь 1", "Якорь 2");

        JsonNode transcriptTurns = completed.required("transcript").required("turns");
        assertThat(transcriptTurns.size()).isEqualTo(11);
        assertThat(transcriptTurns.get(0).required("content").asString()).isEqualTo("Кто ты, путник?");
        for (int i = 1; i <= 5; i++) {
            JsonNode player = transcriptTurns.get(2 * i - 1);
            JsonNode director = transcriptTurns.get(2 * i);
            assertThat(player.required("role").asString()).isEqualTo("PLAYER");
            assertThat(player.required("content").asString()).isEqualTo("Ответ " + i);
            assertThat(director.required("role").asString()).isEqualTo("DIRECTOR");
            assertThat(player.has("createdAt")).isTrue();
            assertThat(director.has("createdAt")).isTrue();
        }
        assertThat(transcriptTurns.get(2).required("content").asString()).isEqualTo("Ранний вопрос?");
        assertThat(transcriptTurns.get(10).required("content").asString()).isEqualTo("Финал?");

        JsonNode fetched = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(fetched.required("status").asString()).isEqualTo("COMPLETED");
        assertThat(fetched.required("sessionAnchors")).isEqualTo(anchors);

        List<AiUsageLedgerRecord> ledger = ledgerRows(owner, OP);
        assertThat(ledger).hasSize(6);
        for (AiUsageLedgerRecord row : ledger) {
            assertThat(row.getStatus()).isEqualTo("SUCCESS");
            assertThat(row.getModel()).isEqualTo(MODEL);
            assertThat(row.getPromptVersion()).isEqualTo(PROMPT_VERSION);
            assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
            assertThat(row.getInputTokens()).isEqualTo(100);
            assertThat(row.getOutputTokens()).isEqualTo(20);
            assertThat(row.getLatencyMs()).isGreaterThanOrEqualTo(0);
            JsonNode metadata = metadata(row);
            assertThat(metadata.propertyNames()).containsExactlyInAnyOrder("schema_version", "character_id");
            assertThat(metadata.required("schema_version").asInt()).isOne();
            assertThat(metadata.required("character_id").asString()).isEqualTo(character.toString());
        }

        List<GeminiStubServer.Request> requests = generateRequests();
        assertThat(requests).hasSize(6);
        for (GeminiStubServer.Request request : requests) {
            assertThat(request.model()).isEqualTo(MODEL);
            assertThat(request.responseMimeType()).isEqualTo("application/json");
            JsonNode schema = request.responseJsonSchema();
            assertThat(schema.required("type").asString()).isEqualTo("object");
            assertThat(schema.required("required").valueStream().map(JsonNode::asString).toList())
                .containsExactlyInAnyOrder("reply", "complete", "anchors");
            String system = request.systemInstruction();
            assertThat(system).contains("blitz_v1", "### Core Identity", "Keep the oath",
                "### Voice Profile", "### Session State", "### Lore: Архив", "Архив хранит клятву стражи.");
        }
        assertThat(requests.get(0).userMessage()).contains("Начни блиц-настройку");
        assertThat(requests.get(1).userMessage()).contains("DIRECTOR: Кто ты, путник?", "PLAYER: Ответ 1");
        assertThat(requests.get(5).userMessage()).contains("PLAYER: Ответ 4", "PLAYER: Ответ 5");
    }

    @Test
    void forcesCompletionOnSeventhAnswerAndRejectsNonBlitzOrFinishedTurns() throws Exception {
        Session owner = devLogin("stage3_blitz_owner2");
        UUID campaign = createCampaign(owner, "Emberhold");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);

        GEMINI.enqueueText(BLITZ_START);
        for (int i = 1; i <= 6; i++) {
            GEMINI.enqueueText(blitzReply("Вопрос " + i + "?", false, List.of()));
        }
        GEMINI.enqueueText(blitzReply("Последний вопрос?", false, List.of("Последний якорь")));

        JsonNode started = post(owner, base + "/prep-sessions/blitz", null, 201);
        UUID sessionId = UUID.fromString(started.required("id").asString());
        String turnsPath = base + "/prep-sessions/" + sessionId + "/blitz/turns";
        for (int i = 1; i <= 6; i++) {
            JsonNode updated = post(owner, turnsPath, Map.of("content", "Ответ " + i), 200);
            assertThat(updated.required("status").asString()).as("answer %s", i).isEqualTo("ACTIVE");
        }
        JsonNode completed = post(owner, turnsPath, Map.of("content", "Ответ 7"), 200);
        assertThat(completed.required("status").asString()).isEqualTo("COMPLETED");
        assertThat(completed.required("completedAt").isNull()).isFalse();
        assertThat(completed.required("transcript").required("turns").size()).isEqualTo(15);
        assertThat(completed.required("sessionAnchors").required("anchors").valueStream().map(JsonNode::asString)
            .toList()).containsExactly("Последний якорь");
        assertThat(generateRequests()).hasSize(8);
        assertThat(ledgerRows(owner, OP)).hasSize(8).allMatch(row -> "SUCCESS".equals(row.getStatus()));

        JsonNode rejected = post(owner, turnsPath, Map.of("content", "Лишний ответ"), 400);
        assertThat(rejected.required("status").asInt()).isEqualTo(400);

        JsonNode live = createLiveScene(owner, campaign, character,
            turns("DIRECTOR", "Сцена", "PLAYER", "Реплика"));
        UUID liveId = UUID.fromString(live.required("id").asString());
        post(owner, base + "/prep-sessions/" + liveId + "/blitz/turns", Map.of("content", "Не тот режим"), 400);
        put(owner, base + "/prep-sessions/" + sessionId + "/transcript",
            Map.of("turns", turns("PLAYER", "Нельзя")), 400);

        assertThat(generateRequests()).hasSize(8);
        assertThat(ledgerRows(owner, OP)).hasSize(8);
        JsonNode unchanged = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(unchanged.required("transcript").required("turns").size()).isEqualTo(15);
    }

    @Test
    void reportsProviderAndSchemaFailuresWithErrorLedgerAndNoSession() throws Exception {
        Session owner = devLogin("stage3_blitz_owner3");
        Session other = devLogin("stage3_blitz_other");
        UUID campaign = createCampaign(owner, "Hollowmere");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);

        GEMINI.respondWithError(500);
        JsonNode providerProblem = post(owner, base + "/prep-sessions/blitz", null, 502);
        assertThat(providerProblem.required("detail").asString()).isEqualTo("AI generation failed");
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isZero();
        assertThat(ledgerRows(owner, OP)).hasSize(1);
        AiUsageLedgerRecord firstError = ledgerRows(owner, OP).getFirst();
        assertErrorRow(firstError, character, null);
        assertThat(generateRequests()).hasSize(1);

        for (String bad : List.of("not json", "{\"reply\":\"ok\",\"complete\":\"false\",\"anchors\":[]}")) {
            GEMINI.respondWithText(bad);
            post(owner, base + "/prep-sessions/blitz", null, 502);
        }
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isZero();
        assertThat(ledgerRows(owner, OP)).hasSize(3).allMatch(row -> "ERROR".equals(row.getStatus()));
        assertThat(generateRequests()).hasSize(3);

        GEMINI.respondWithText(BLITZ_START);
        JsonNode started = post(owner, base + "/prep-sessions/blitz", null, 201);
        UUID sessionId = UUID.fromString(started.required("id").asString());
        List<AiUsageLedgerRecord> afterStart = ledgerRows(owner, OP);
        assertThat(afterStart).hasSize(4);
        assertThat(afterStart.stream().filter(row -> "SUCCESS".equals(row.getStatus())).toList())
            .singleElement()
            .satisfies(row -> {
                assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
                assertThat(row.getInputTokens()).isEqualTo(100);
                assertThat(row.getOutputTokens()).isEqualTo(20);
            });

        String turnsPath = base + "/prep-sessions/" + sessionId + "/blitz/turns";
        GEMINI.respondWithError(429);
        post(owner, turnsPath, Map.of("content", "Ответ"), 502);
        List<AiUsageLedgerRecord> afterProviderError = ledgerRows(owner, OP);
        assertThat(afterProviderError).hasSize(5);
        AiUsageLedgerRecord answerError = afterProviderError.getLast();
        assertErrorRow(answerError, character, sessionId);

        GEMINI.respondWithText("{\"reply\":\"ok\",\"complete\":false}");
        post(owner, turnsPath, Map.of("content", "Ответ"), 502);
        List<AiUsageLedgerRecord> afterSchemaError = ledgerRows(owner, OP);
        assertThat(afterSchemaError).hasSize(6);
        assertErrorRow(afterSchemaError.getLast(), character, sessionId);
        assertThat(generateRequests()).hasSize(6);

        for (Object invalidBody : List.of(
            Map.of("content", "   "),
            Map.of("content", "x".repeat(2001)),
            Map.of("content", "ok", "extra", 1),
            Map.of(),
            "{",
            Map.of("content", 42)
        )) {
            post(owner, turnsPath, invalidBody, 400);
        }
        assertThat(ledgerRows(owner, OP)).hasSize(6);
        assertThat(generateRequests()).hasSize(6);

        post(owner, base + "/prep-sessions/" + UUID.randomUUID() + "/blitz/turns", Map.of("content", "ok"), 404);
        post(other, turnsPath, Map.of("content", "ok"), 404);
        post(other, base + "/prep-sessions/blitz", null, 404);
        assertThat(ledgerRows(other, OP)).isEmpty();
        assertThat(ledgerRows(owner, OP)).hasSize(6);
        assertThat(generateRequests()).hasSize(6);

        JsonNode stillActive = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stillActive.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(stillActive.required("transcript").required("turns").size()).isEqualTo(1);
    }

    private static void assertErrorRow(AiUsageLedgerRecord row, UUID character, UUID sessionId) {
        assertThat(row.getStatus()).isEqualTo("ERROR");
        assertThat(row.getModel()).isEqualTo(MODEL);
        assertThat(row.getPromptVersion()).isEqualTo(PROMPT_VERSION);
        assertThat(row.getInputTokens()).isZero();
        assertThat(row.getOutputTokens()).isZero();
        assertThat(row.getLatencyMs()).isGreaterThanOrEqualTo(0);
        if (sessionId == null) {
            assertThat(row.getPrepSessionId()).isNull();
        } else {
            assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
        }
        JsonNode metadata = metadata(row);
        assertThat(metadata.propertyNames()).containsExactlyInAnyOrder("schema_version", "character_id");
        assertThat(metadata.required("schema_version").asInt()).isOne();
        assertThat(metadata.required("character_id").asString()).isEqualTo(character.toString());
    }
}
