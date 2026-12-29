package com.dndprep.ai.internal;

import static com.dndprep.shared.jooq.generated.prep.tables.PrepSessions.PREP_SESSIONS;
import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

@TestPropertySource(properties = "test.stage3.context=analysis")
class Stage3AnalysisIntegrationTest extends AbstractStage3KeyedIntegrationTest {

    private static final String OP = "POST_SCENE_ANALYSIS";
    private static final String MODEL = "gemini-2.5-flash";
    private static final String PROMPT_VERSION = "post_scene_director_v1";

    @Autowired private PostSceneAnalysisRetryScheduler analysisRetryScheduler;

    @Test
    void analyzesTranscriptThroughOutboxAndCreatesChallengesWithCitations() throws Exception {
        Session owner = devLogin("stage3_analysis_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        UUID pinned = createLore(owner, campaign, "Архив", "Архив хранит клятву стражи.", true);
        String base = characterBase(campaign, character);

        JsonNode created = createLiveScene(owner, campaign, character, fixtureTurns());
        UUID sessionId = UUID.fromString(created.required("id").asString());
        assertThat(created.required("mode").asString()).isEqualTo("LIVE_SCENE");
        assertThat(created.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(created.required("promptVersion").asString()).isEqualTo(PROMPT_VERSION);
        assertThat(created.required("attachedLoreIds").isEmpty()).isTrue();
        assertThat(created.required("transcript").required("turns").size()).isEqualTo(4);
        assertThat(created.required("coachFeedback").isNull()).isTrue();
        assertThat(created.required("completedAt").isNull()).isTrue();
        JsonNode initialTurns = created.required("transcript").required("turns");
        assertThat(initialTurns.get(0).required("role").asString()).isEqualTo("DIRECTOR");
        assertThat(initialTurns.get(1).required("role").asString()).isEqualTo("PLAYER");
        assertThat(initialTurns.get(1).required("content").asString())
            .isEqualTo("Я поднимаю фонарь и говорю: «Мы пришли с миром».");

        GEMINI.respondWithText(fixture("director_valiant_response.json"), 321, 123);
        String analyzePath = base + "/prep-sessions/" + sessionId + "/analyze";
        JsonNode analyzing = post(owner, analyzePath, null, 202);
        assertThat(analyzing.required("status").asString()).isEqualTo("ANALYZING");
        assertThat(analyzing.required("completedAt").isNull()).isTrue();

        await("analysis completed", () -> "COMPLETED".equals(sessionStatus(owner, base, sessionId)));

        JsonNode session = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(session.required("status").asString()).isEqualTo("COMPLETED");
        assertThat(session.required("completedAt").isNull()).isFalse();
        assertThat(session.required("attachedLoreIds").valueStream().map(JsonNode::asString).toList())
            .containsExactly(pinned.toString());
        assertThat(session.required("transcript").required("turns").size()).isEqualTo(4);
        assertThat(session.required("transcript").required("turns").get(1).required("content").asString())
            .isEqualTo(initialTurns.get(1).required("content").asString());
        assertThat(session.required("transcript").required("turns").get(1).required("createdAt").asString())
            .isEqualTo(initialTurns.get(1).required("createdAt").asString());
        assertThat(session.required("sessionAnchors").required("anchors").isEmpty()).isTrue();

        JsonNode feedback = session.required("coachFeedback");
        assertThat(feedback.propertyNames()).containsExactlyInAnyOrder(
            "schemaVersion", "inCharacterHits", "outOfCharacterBreaks", "suggestedStateUpdates", "newChallenges");
        assertThat(feedback.required("schemaVersion").asInt()).isOne();
        assertThat(feedback.required("inCharacterHits").size()).isEqualTo(1);
        JsonNode hit = feedback.required("inCharacterHits").get(0);
        assertThat(hit.propertyNames()).containsExactlyInAnyOrder("quote", "trait", "explanation");
        assertThat(hit.required("quote").asString()).isEqualTo("Мы пришли с миром");
        assertThat(hit.required("trait").asString()).isEqualTo("Дипломатия");
        assertThat(hit.required("explanation").asString()).contains("Правда");
        assertThat(feedback.required("outOfCharacterBreaks").size()).isEqualTo(1);
        JsonNode breakItem = feedback.required("outOfCharacterBreaks").get(0);
        assertThat(breakItem.propertyNames()).containsExactlyInAnyOrder(
            "quote", "violatedRule", "alternativeLine", "explanation");
        assertThat(breakItem.required("quote").asString()).isEqualTo("Я не отступаю");
        assertThat(breakItem.required("violatedRule").asString()).isEqualTo("Упрямство вместо гибкости");
        assertThat(breakItem.required("alternativeLine").asString()).isEqualTo("Я опускаю фонарь и жду ответа стража.");
        assertThat(breakItem.required("explanation").asString()).contains("Хвастовство");
        JsonNode state = feedback.required("suggestedStateUpdates");
        assertThat(state.propertyNames()).containsExactlyInAnyOrder("emotionalTone", "activeHooks");
        assertThat(state.required("emotionalTone").asString()).isEqualTo("Решимость");
        assertThat(state.required("activeHooks").valueStream().map(JsonNode::asString).toList())
            .containsExactly("Фонарь", "Клятва архивной стражи");
        JsonNode newChallenges = feedback.required("newChallenges");
        assertThat(newChallenges.size()).isEqualTo(2);
        assertThat(newChallenges.get(0).required("title").asString()).isEqualTo("Мирный жест");
        assertThat(newChallenges.get(0).required("triggerCue").asString()).isEqualTo("Когда стражник хватается за меч");
        assertThat(newChallenges.get(1).required("title").asString()).isEqualTo("Клятва стражи");
        assertThat(newChallenges.get(1).required("triggerCue").asString())
            .isEqualTo("Когда в разговоре звучит слово «клятва»");

        String storedFeedback = dsl.select(PREP_SESSIONS.COACH_FEEDBACK).from(PREP_SESSIONS)
            .where(PREP_SESSIONS.ID.eq(sessionId)).fetchSingle().value1().data();
        JsonNode stored = jsonb(storedFeedback);
        assertThat(stored.propertyNames()).containsExactlyInAnyOrder(
            "schema_version", "in_character_hits", "out_of_character_breaks",
            "suggested_state_updates", "new_challenges");
        assertThat(stored.required("schema_version").asInt()).isOne();
        assertThat(stored.required("in_character_hits").get(0).required("quote").asString())
            .isEqualTo("Мы пришли с миром");
        assertThat(stored.required("suggested_state_updates").propertyNames())
            .containsExactlyInAnyOrder("emotional_tone", "active_hooks");
        assertThat(stored.required("suggested_state_updates").required("emotional_tone").asString())
            .isEqualTo("Решимость");
        assertThat(stored.required("new_challenges").get(0).required("trigger_cue").asString())
            .isEqualTo("Когда стражник хватается за меч");
        assertThat(storedFeedback).doesNotContain("schemaVersion", "newChallenges", "emotionalTone", "triggerCue");

        JsonNode challengesPage = get(owner, base + "/challenges?status=ACTIVE", 200);
        assertThat(challengesPage.required("total").intValue()).isEqualTo(2);
        JsonNode challengeItems = challengesPage.required("items");
        assertThat(challengeItems.size()).isEqualTo(2);
        for (JsonNode item : challengeItems) {
            assertThat(item.required("sourceSessionId").asString()).isEqualTo(sessionId.toString());
            assertThat(item.required("characterId").asString()).isEqualTo(character.toString());
            assertThat(item.required("status").asString()).isEqualTo("ACTIVE");
        }
        Map<String, JsonNode> byTitle = new java.util.HashMap<>();
        challengeItems.forEach(item -> byTitle.put(item.required("title").asString(), item));
        assertThat(byTitle.keySet()).containsExactlyInAnyOrder("Мирный жест", "Клятва стражи");
        assertThat(byTitle.get("Мирный жест").required("triggerCue").asString())
            .isEqualTo("Когда стражник хватается за меч");
        JsonNode activeChallenges = get(owner, base + "/cheat-sheet", 200).required("activeChallenges");
        assertThat(activeChallenges.size()).isEqualTo(2);

        List<AiUsageLedgerRecord> ledger = ledgerRows(owner, OP);
        assertThat(ledger).hasSize(1);
        AiUsageLedgerRecord row = ledger.getFirst();
        assertThat(row.getStatus()).isEqualTo("SUCCESS");
        assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
        assertThat(row.getModel()).isEqualTo(MODEL);
        assertThat(row.getPromptVersion()).isEqualTo(PROMPT_VERSION);
        assertThat(row.getInputTokens()).isEqualTo(321);
        assertThat(row.getOutputTokens()).isEqualTo(123);
        assertThat(row.getLatencyMs()).isGreaterThanOrEqualTo(0);
        JsonNode metadata = metadata(row);
        assertThat(metadata.propertyNames()).containsExactlyInAnyOrder("schema_version", "character_id", "attempt");
        assertThat(metadata.required("schema_version").asInt()).isOne();
        assertThat(metadata.required("character_id").asString()).isEqualTo(character.toString());
        assertThat(metadata.required("attempt").intValue()).isOne();
        assertThat(row.getMetadata().data()).doesNotContain("Стражник", "Мы пришли с миром", "Архив");

        PublicationRow publication = analysisPublication(sessionId);
        assertThat(publication).isNotNull();
        assertThat(publication.status()).isEqualTo("COMPLETED");
        assertThat(publication.attempts()).isEqualTo(1);
        assertThat(publication.completionDate()).isNotNull();

        List<GeminiStubServer.Request> requests = generateRequests();
        assertThat(requests).hasSize(1);
        GeminiStubServer.Request request = requests.getFirst();
        assertThat(request.model()).isEqualTo(MODEL);
        assertThat(request.responseMimeType()).isEqualTo("application/json");
        assertThat(request.responseJsonSchema().required("required").valueStream().map(JsonNode::asString).toList())
            .containsExactlyInAnyOrder(
                "inCharacterHits", "outOfCharacterBreaks", "suggestedStateUpdates", "newChallenges");
        assertThat(request.systemInstruction()).contains("post_scene_director_v1", "### Core Identity",
            "Keep the oath", "### Lore: Архив", "Архив хранит клятву стражи.");
        assertThat(request.userMessage())
            .startsWith("Транскрипт сцены:")
            .contains("DIRECTOR: Стражник преграждает путь к архиву.",
                "PLAYER: Я поднимаю фонарь и говорю: «Мы пришли с миром».");

        JsonNode secondAnalyze = post(owner, analyzePath, null, 400);
        assertThat(secondAnalyze.required("detail").asString()).contains("cannot be analyzed in status COMPLETED");
        assertThat(ledgerRows(owner, OP)).hasSize(1);
        assertThat(generateRequests()).hasSize(1);
        assertThat(analysisPublications(sessionId)).hasSize(1);
    }

    @Test
    void rejectsFakeQuoteFailsSessionAndRetriesAtMostThreeAttempts() throws Exception {
        Session owner = devLogin("stage3_analysis_owner2");
        UUID campaign = createCampaign(owner, "Emberhold");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);

        JsonNode created = createLiveScene(owner, campaign, character, fixtureTurns());
        UUID sessionId = UUID.fromString(created.required("id").asString());
        GEMINI.respondWithText(fixture("director_fake_quote_response.json"), 100, 50);

        post(owner, base + "/prep-sessions/" + sessionId + "/analyze", null, 202);
        await("first analysis attempt failed", () -> {
            PublicationRow publication = analysisPublication(sessionId);
            return publication != null
                && "FAILED".equals(publication.status())
                && publication.attempts() != null
                && publication.attempts() == 1
                && publication.completionDate() == null
                && ledgerCount(owner, OP) == 1;
        });

        JsonNode failed = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(failed.required("status").asString()).isEqualTo("FAILED");
        assertThat(failed.required("coachFeedback").isNull()).isTrue();
        assertThat(failed.required("completedAt").isNull()).isTrue();
        assertThat(get(owner, base + "/challenges", 200).required("total").intValue()).isZero();
        assertThat(generateRequests()).hasSize(1);

        List<AiUsageLedgerRecord> firstRows = ledgerRows(owner, OP);
        assertThat(firstRows).hasSize(1);
        assertErrorRow(firstRows.getFirst(), character, sessionId, 1);

        analysisRetryScheduler.resubmitDue();
        await("second analysis attempt failed", () -> {
            PublicationRow publication = analysisPublication(sessionId);
            return publication != null
                && "FAILED".equals(publication.status())
                && publication.attempts() != null
                && publication.attempts() == 2
                && publication.completionDate() == null
                && ledgerCount(owner, OP) == 2;
        });
        assertThat(generateRequests()).hasSize(2);

        analysisRetryScheduler.resubmitDue();
        await("third analysis attempt exhausted", () -> {
            PublicationRow publication = analysisPublication(sessionId);
            return publication != null
                && "COMPLETED".equals(publication.status())
                && publication.attempts() != null
                && publication.attempts() == 3
                && publication.completionDate() != null
                && ledgerCount(owner, OP) == 3;
        });
        assertThat(generateRequests()).hasSize(3);

        List<AiUsageLedgerRecord> rows = ledgerRows(owner, OP);
        assertThat(rows).hasSize(3);
        Map<Integer, AiUsageLedgerRecord> byAttempt = rows.stream()
            .collect(Collectors.toMap(r -> metadata(r).required("attempt").intValue(), Function.identity()));
        assertThat(byAttempt.keySet()).containsExactlyInAnyOrder(1, 2, 3);
        for (int attempt = 1; attempt <= 3; attempt++) {
            assertErrorRow(byAttempt.get(attempt), character, sessionId, attempt);
        }

        analysisRetryScheduler.resubmitDue();
        Thread.sleep(250);
        assertThat(ledgerRows(owner, OP)).hasSize(3);
        assertThat(generateRequests()).hasSize(3);
        PublicationRow exhausted = analysisPublication(sessionId);
        assertThat(exhausted.attempts()).isEqualTo(3);
        assertThat("COMPLETED".equals(exhausted.status())).isTrue();

        JsonNode stillFailed = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stillFailed.required("status").asString()).isEqualTo("FAILED");
        assertThat(stillFailed.required("coachFeedback").isNull()).isTrue();
        assertThat(get(owner, base + "/challenges", 200).required("total").intValue()).isZero();
    }

    @Test
    void rejectsEmptyTranscriptAndHidesForeignSessions() throws Exception {
        Session owner = devLogin("stage3_analysis_owner3");
        Session other = devLogin("stage3_analysis_other");
        UUID campaign = createCampaign(owner, "Hollowmere");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);

        JsonNode emptyScene = createLiveScene(owner, campaign, character, fixtureTurns());
        UUID emptyId = UUID.fromString(emptyScene.required("id").asString());
        setTranscriptEmpty(emptyId);

        JsonNode emptyProblem = post(owner, base + "/prep-sessions/" + emptyId + "/analyze", null, 400);
        assertThat(emptyProblem.required("detail").asString()).isEqualTo("Transcript is empty");
        assertThat(get(owner, base + "/prep-sessions/" + emptyId, 200).required("status").asString())
            .isEqualTo("ACTIVE");
        assertThat(analysisPublications(emptyId)).isEmpty();
        assertThat(ledgerRows(owner, OP)).isEmpty();
        assertThat(generateRequests()).isEmpty();

        JsonNode scene = createLiveScene(owner, campaign, character, fixtureTurns());
        UUID sessionId = UUID.fromString(scene.required("id").asString());
        post(other, base + "/prep-sessions/" + sessionId + "/analyze", null, 404);
        get(other, base + "/prep-sessions/" + sessionId, 404);
        put(other, base + "/prep-sessions/" + sessionId + "/transcript",
            Map.of("turns", turns("PLAYER", "Чужая правка")), 404);
        post(owner, base + "/prep-sessions/" + UUID.randomUUID() + "/analyze", null, 404);
        post(owner, characterBase(campaign, UUID.randomUUID()) + "/prep-sessions/" + sessionId + "/analyze", null, 404);
        post(owner, characterBase(UUID.randomUUID(), character) + "/prep-sessions/" + sessionId + "/analyze", null, 404);

        assertThat(analysisPublications(sessionId)).isEmpty();
        assertThat(ledgerRows(owner, OP)).isEmpty();
        assertThat(ledgerRows(other, OP)).isEmpty();
        assertThat(generateRequests()).isEmpty();
        JsonNode unchanged = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(unchanged.required("status").asString()).isEqualTo("ACTIVE");
        List<String> contents = new ArrayList<>();
        unchanged.required("transcript").required("turns").forEach(turn -> contents.add(turn.required("content").asString()));
        assertThat(contents).doesNotContain("Чужая правка");
    }

    private String sessionStatus(Session user, String base, UUID sessionId) {
        return get(user, base + "/prep-sessions/" + sessionId, 200).required("status").asString();
    }

    private static void assertErrorRow(AiUsageLedgerRecord row, UUID character, UUID sessionId, int attempt) {
        assertThat(row.getStatus()).isEqualTo("ERROR");
        assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
        assertThat(row.getModel()).isEqualTo(MODEL);
        assertThat(row.getPromptVersion()).isEqualTo(PROMPT_VERSION);
        assertThat(row.getInputTokens()).isZero();
        assertThat(row.getOutputTokens()).isZero();
        assertThat(row.getLatencyMs()).isGreaterThanOrEqualTo(0);
        JsonNode metadata = metadata(row);
        assertThat(metadata.propertyNames()).containsExactlyInAnyOrder("schema_version", "character_id", "attempt");
        assertThat(metadata.required("schema_version").asInt()).isOne();
        assertThat(metadata.required("character_id").asString()).isEqualTo(character.toString());
        assertThat(metadata.required("attempt").intValue()).isEqualTo(attempt);
        assertThat(row.getMetadata().data()).doesNotContain("Стражник", "меч");
    }
}
