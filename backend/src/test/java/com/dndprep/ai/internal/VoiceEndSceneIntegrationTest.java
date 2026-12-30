package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.VoiceWsTestClient;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class VoiceEndSceneIntegrationTest extends AbstractVoiceIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Test
    void endSceneWithTranscriptRunsOutboxAnalysisAndCreatesChallenges() throws Exception {
        Session owner = devLogin("voice_end_scene_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());
        GEMINI.respondWithText(fixture("director_valiant_response.json"), 321, 123);

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages(
                "realtimeInput",
                GeminiStubServer.liveUsageMetadata(120, 40),
                GeminiStubServer.liveOutputTranscription("Стражник преграждает путь к архиву.", true),
                GeminiStubServer.liveTurnComplete(),
                GeminiStubServer.liveInputTranscription("Я поднимаю фонарь и говорю: «Мы пришли с миром».", true),
                GeminiStubServer.liveTurnComplete(),
                GeminiStubServer.liveOutputTranscription("Он хмурится, но не обнажает меч.", true),
                GeminiStubServer.liveTurnComplete(),
                GeminiStubServer.liveInputTranscription(
                    "Я не отступаю и напоминаю о клятве архивной стражи.", true),
                GeminiStubServer.liveTurnComplete()
            );

            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, TIMEOUT);
            awaitTranscriptDeltas(client, 4);

            client.sendText("{\"type\":\"end_scene\"}");
            assertThat(client.awaitClosed(TIMEOUT)).isEqualTo(1000);
        }

        await("success ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        await("analysis publication completed", () -> {
            List<PublicationRow> rows = analysisPublications(sessionId);
            return rows.size() == 1 && "COMPLETED".equals(rows.getFirst().status())
                && rows.getFirst().completionDate() != null;
        });
        await("analysis completed", () ->
            "COMPLETED".equals(get(owner, base + "/prep-sessions/" + sessionId, 200)
                .required("status").asString()));

        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("SUCCESS");
        assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
        assertThat(row.getInputTokens()).isEqualTo(120);
        assertThat(row.getOutputTokens()).isEqualTo(40);
        assertThat(row.getAudioSeconds()).isEqualByComparingTo(new BigDecimal("0.02"));
        JsonNode meta = metadata(row);
        assertThat(meta.required("schema_version").asInt()).isOne();
        assertThat(meta.required("character_id").asString()).isEqualTo(character.toString());
        assertThat(meta.required("resumptions").asInt()).isZero();
        assertThat(meta.required("skipped_analysis").asBoolean()).isFalse();

        JsonNode session = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(session.required("status").asString()).isEqualTo("COMPLETED");
        assertThat(session.required("completedAt").isNull()).isFalse();
        JsonNode turns = session.required("transcript").required("turns");
        assertThat(turns).hasSize(4);
        assertThat(turns.get(0).required("role").asString()).isEqualTo("DIRECTOR");
        assertThat(turns.get(0).required("content").asString())
            .isEqualTo("Стражник преграждает путь к архиву.");
        assertThat(turns.get(1).required("role").asString()).isEqualTo("PLAYER");
        assertThat(turns.get(1).required("content").asString())
            .isEqualTo("Я поднимаю фонарь и говорю: «Мы пришли с миром».");
        assertThat(turns.get(2).required("role").asString()).isEqualTo("DIRECTOR");
        assertThat(turns.get(2).required("content").asString())
            .isEqualTo("Он хмурится, но не обнажает меч.");
        assertThat(turns.get(3).required("role").asString()).isEqualTo("PLAYER");
        assertThat(turns.get(3).required("content").asString())
            .isEqualTo("Я не отступаю и напоминаю о клятве архивной стражи.");

        JsonNode feedback = session.required("coachFeedback");
        assertThat(feedback.required("inCharacterHits").get(0).required("quote").asString())
            .isEqualTo("Мы пришли с миром");
        assertThat(feedback.required("outOfCharacterBreaks").get(0).required("quote").asString())
            .isEqualTo("Я не отступаю");
        assertThat(feedback.required("newChallenges").size()).isEqualTo(2);

        JsonNode challenges = get(owner, base + "/challenges?status=ACTIVE", 200);
        assertThat(challenges.required("total").intValue()).isEqualTo(2);
        for (JsonNode item : challenges.required("items")) {
            assertThat(item.required("sourceSessionId").asString()).isEqualTo(sessionId.toString());
        }

        assertThat(ledgerCount(owner, "LIVE_SCENE")).isOne();
        assertThat(ledgerCount(owner, "POST_SCENE_ANALYSIS")).isOne();
        assertThat(analysisPublications(sessionId)).hasSize(1);
        await("upstream closed", () -> GEMINI.liveOpenConnectionCount() == 0);
    }

    @Test
    void endSceneWithEmptyTranscriptSkipsAnalysisAndKeepsSceneActive() throws Exception {
        Session owner = devLogin("voice_end_scene_empty_owner");
        UUID campaign = createCampaign(owner, "Mistfall");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");
            client.sendText("{\"type\":\"end_scene\"}");
            assertThat(client.awaitClosed(TIMEOUT)).isEqualTo(1000);
        }

        await("success ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("SUCCESS");
        assertThat(row.getInputTokens()).isZero();
        assertThat(row.getOutputTokens()).isZero();
        assertThat(row.getAudioSeconds()).isEqualByComparingTo(BigDecimal.ZERO);
        JsonNode meta = metadata(row);
        assertThat(meta.required("skipped_analysis").asBoolean()).isTrue();
        assertThat(meta.required("character_id").asString()).isEqualTo(character.toString());

        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(stored.required("completedAt").isNull()).isTrue();
        assertThat(stored.required("transcript").required("turns").isEmpty()).isTrue();
        assertThat(analysisPublications(sessionId)).isEmpty();
        assertThat(ledgerCount(owner, "POST_SCENE_ANALYSIS")).isZero();
        await("upstream closed", () -> GEMINI.liveOpenConnectionCount() == 0);
    }

    @Test
    void duplicateEndSceneDoesNotCreateSecondPublicationOrLedgerRow() throws Exception {
        Session owner = devLogin("voice_end_scene_duplicate_owner");
        UUID campaign = createCampaign(owner, "Emberfall");
        UUID character = createCharacter(owner, campaign);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());
        GEMINI.respondWithText(fixture("director_valiant_response.json"), 321, 123);

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages(
                "realtimeInput",
                GeminiStubServer.liveInputTranscription("Я поднимаю фонарь и говорю: «Мы пришли с миром».", true),
                GeminiStubServer.liveTurnComplete(),
                GeminiStubServer.liveInputTranscription(
                    "Я не отступаю и напоминаю о клятве архивной стражи.", true),
                GeminiStubServer.liveTurnComplete()
            );
            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, TIMEOUT);
            awaitTranscriptDeltas(client, 2);

            client.sendText("{\"type\":\"end_scene\"}");
            try {
                client.sendText("{\"type\":\"end_scene\"}");
            } catch (RuntimeException ignored) {
                // The server may already have closed the socket after the first end_scene.
            }
            assertThat(client.awaitClosed(TIMEOUT)).isEqualTo(1000);
        }

        await("analysis completed", () -> {
            List<PublicationRow> rows = analysisPublications(sessionId);
            return rows.size() == 1 && "COMPLETED".equals(rows.getFirst().status())
                && "COMPLETED".equals(get(owner,
                    characterBase(campaign, character) + "/prep-sessions/" + sessionId, 200)
                    .required("status").asString());
        });
        Thread.sleep(300);

        assertThat(analysisPublications(sessionId)).hasSize(1);
        assertThat(ledgerCount(owner, "LIVE_SCENE")).isOne();
        assertThat(ledgerRows(owner, "LIVE_SCENE").getFirst().getStatus()).isEqualTo("SUCCESS");
        assertThat(ledgerCount(owner, "POST_SCENE_ANALYSIS")).isOne();
    }

    private void awaitTranscriptDeltas(VoiceWsTestClient client, int expected) {
        List<JsonNode> deltas = new ArrayList<>();
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (deltas.size() < expected) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new AssertionError("Timed out waiting for transcript deltas; got " + deltas.size());
            }
            VoiceWsTestClient.Inbound event = client.nextEvent(Duration.ofNanos(remaining));
            if (event.isBinary()) {
                continue;
            }
            JsonNode node = JSON.readTree(event.text());
            JsonNode type = node.get("type");
            if (type != null && "transcript_delta".equals(type.asString())) {
                deltas.add(node);
            }
        }
    }
}
