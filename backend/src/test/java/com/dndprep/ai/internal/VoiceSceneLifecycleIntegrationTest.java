package com.dndprep.ai.internal;

import static com.dndprep.shared.jooq.generated.prep.tables.PrepSessions.PREP_SESSIONS;
import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.GeminiStubServer.LiveFrame;
import com.dndprep.VoiceWsTestClient;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class VoiceSceneLifecycleIntegrationTest extends AbstractVoiceIntegrationTest {

    @Test
    void createsVoiceSceneAndKeepsOwnershipCsrfAndExistingSceneContract() throws Exception {
        Session owner = devLogin("voice_lifecycle_owner");
        Session other = devLogin("voice_lifecycle_other");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);

        JsonNode created = createVoiceScene(owner, campaign, character);
        UUID sessionId = UUID.fromString(created.required("id").asString());
        assertThat(created.propertyNames()).containsExactlyInAnyOrder(
            "id", "characterId", "mode", "status", "promptVersion", "attachedLoreIds", "transcript",
            "coachFeedback", "sessionAnchors", "startedAt", "completedAt", "createdAt", "updatedAt");
        assertThat(created.required("characterId").asString()).isEqualTo(character.toString());
        assertThat(created.required("mode").asString()).isEqualTo("LIVE_SCENE");
        assertThat(created.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(created.required("promptVersion").asString()).isEqualTo("live_scene_v1");
        assertThat(created.required("attachedLoreIds").isEmpty()).isTrue();
        assertThat(created.required("transcript").required("schemaVersion").asInt()).isOne();
        assertThat(created.required("transcript").required("turns").isEmpty()).isTrue();
        assertThat(created.required("coachFeedback").isNull()).isTrue();
        assertThat(created.required("completedAt").isNull()).isTrue();
        assertThat(created.required("sessionAnchors").isObject()).isTrue();
        assertThat(analysisPublications(sessionId)).isEmpty();

        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("promptVersion").asString()).isEqualTo("live_scene_v1");
        assertThat(stored.required("transcript").required("turns").isEmpty()).isTrue();

        JsonNode textScene = createTextScene(owner, campaign, character, fixtureTurns());
        assertThat(textScene.required("mode").asString()).isEqualTo("LIVE_SCENE");
        assertThat(textScene.required("promptVersion").asString()).isEqualTo("post_scene_director_v1");

        post(other, base + "/prep-sessions/live-scene/voice", null, 404);
        post(owner, characterBase(UUID.randomUUID(), character) + "/prep-sessions/live-scene/voice", null, 404);
        post(owner, characterBase(campaign, UUID.randomUUID()) + "/prep-sessions/live-scene/voice", null, 404);

        http.post().uri(base + "/prep-sessions/live-scene/voice")
            .cookie("DNDPREP_SESSION", owner.sessionCookie())
            .exchange((request, response) -> {
                assertThat(response.getStatusCode().value()).isEqualTo(403);
                return null;
            });

        http.get().uri(base + "/prep-sessions/" + sessionId).exchange((request, response) -> {
            assertThat(response.getStatusCode().value()).isEqualTo(401);
            return null;
        });
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isEqualTo(2);
        get(other, base + "/prep-sessions", 404);
    }

    @Test
    void rejectsInvalidVoiceWebSocketHandshakes() throws Exception {
        Session owner = devLogin("voice_handshake_owner");
        Session other = devLogin("voice_handshake_other");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);

        UUID voiceId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());
        UUID textId = UUID.fromString(createTextScene(owner, campaign, character, fixtureTurns())
            .required("id").asString());
        UUID pausedId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());
        dsl.update(PREP_SESSIONS)
            .set(PREP_SESSIONS.STATUS, "PAUSED")
            .where(PREP_SESSIONS.ID.eq(pausedId))
            .execute();

        int port = serverPort();
        assertThat(VoiceWsTestClient.handshakeStatus(port, voiceId.toString(), null, VoiceWsTestClient.ALLOWED_ORIGIN))
            .isEqualTo(401);
        assertThat(VoiceWsTestClient.handshakeStatus(
            port, voiceId.toString(), owner.sessionCookie(), "http://evil.example")).isEqualTo(403);
        assertThat(VoiceWsTestClient.handshakeStatus(port, voiceId.toString(), owner.sessionCookie(), null))
            .isEqualTo(403);
        assertThat(VoiceWsTestClient.handshakeStatus(
            port, UUID.randomUUID().toString(), owner.sessionCookie(), VoiceWsTestClient.ALLOWED_ORIGIN))
            .isEqualTo(404);
        assertThat(VoiceWsTestClient.handshakeStatus(
            port, voiceId.toString(), other.sessionCookie(), VoiceWsTestClient.ALLOWED_ORIGIN))
            .isEqualTo(404);
        assertThat(VoiceWsTestClient.handshakeStatus(
            port, textId.toString(), owner.sessionCookie(), VoiceWsTestClient.ALLOWED_ORIGIN))
            .isEqualTo(409);
        assertThat(VoiceWsTestClient.handshakeStatus(
            port, pausedId.toString(), owner.sessionCookie(), VoiceWsTestClient.ALLOWED_ORIGIN))
            .isEqualTo(409);

        assertThat(GEMINI.liveHandshakeAttempts()).isEmpty();
        assertThat(GEMINI.liveConnectionCount()).isZero();
        assertThat(ledgerCount(owner, "LIVE_SCENE")).isZero();
    }

    @Test
    void connectsOneActiveSessionPerOwnerDeliversStatusAndReleasesOnClose() throws Exception {
        Session owner = devLogin("voice_connect_owner");
        Session other = devLogin("voice_connect_other");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        UUID firstId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());
        UUID secondId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        UUID otherCampaign = createCampaign(other, "Mistfall");
        UUID otherCharacter = createCharacter(other, otherCampaign);
        UUID otherSessionId = UUID.fromString(
            createVoiceScene(other, otherCampaign, otherCharacter).required("id").asString());

        try (VoiceWsTestClient first = connectVoice(owner, firstId)) {
            assertThat(first.nextStatus()).isEqualTo("connecting");
            assertThat(first.nextStatus()).isEqualTo("live");

            LiveFrame setup = GEMINI.awaitLiveFrame("setup", Duration.ofSeconds(5));
            JsonNode payload = setup.json();
            assertThat(payload.at("/setup/model").asString()).isEqualTo("models/gemini-3.8-live");
            assertThat(payload.at("/setup/generationConfig/responseModalities/0").asString()).isEqualTo("AUDIO");
            assertThat(payload.at("/setup/inputAudioTranscription").isObject()).isTrue();
            assertThat(payload.at("/setup/outputAudioTranscription").isObject()).isTrue();
            String instruction = payload.at("/setup/systemInstruction/parts/0/text").asString();
            assertThat(instruction).contains("### Инструкция режима");
            assertThat(instruction).contains("(live_scene_v1)");
            assertThat(instruction).contains("Keep the oath");
            assertThat(instruction).contains("Let us recall");
            assertThat(payload.at("/setup/tools/0/functionDeclarations/0/name").asString())
                .isEqualTo("lookup_lore");
            assertThat(payload.at("/setup/tools/0/functionDeclarations/0/behavior").asString())
                .isEqualTo("NON_BLOCKING");
            assertThat(payload.at("/setup/sessionResumption").isObject()).isTrue();
            assertThat(GEMINI.liveConnections().getFirst().apiKey()).isEqualTo("test-gemini-key");

            assertThat(VoiceWsTestClient.handshakeStatus(
                serverPort(), firstId.toString(), owner.sessionCookie(), VoiceWsTestClient.ALLOWED_ORIGIN))
                .isEqualTo(409);
            assertThat(VoiceWsTestClient.handshakeStatus(
                serverPort(), secondId.toString(), owner.sessionCookie(), VoiceWsTestClient.ALLOWED_ORIGIN))
                .isEqualTo(409);

            try (VoiceWsTestClient otherClient = connectVoice(other, otherSessionId)) {
                assertThat(otherClient.nextStatus()).isEqualTo("connecting");
                assertThat(otherClient.nextStatus()).isEqualTo("live");
                GEMINI.awaitLiveConnectionCount(2, Duration.ofSeconds(5));
            }
            await("other upstream closed", () ->
                ledgerCount(other, "LIVE_SCENE") == 1 && GEMINI.liveOpenConnectionCount() == 1);

            first.sendClose();
            await("owner ledger finalized", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
            await("upstream closed", () -> GEMINI.liveOpenConnectionCount() == 0);

            try (VoiceWsTestClient second = connectVoiceEventually(owner, secondId)) {
                assertThat(second.nextStatus()).isEqualTo("connecting");
                assertThat(second.nextStatus()).isEqualTo("live");
                second.sendClose();
                await("second owner ledger finalized", () -> ledgerCount(owner, "LIVE_SCENE") == 2);
            }
        }
        assertThat(get(owner, characterBase(campaign, character) + "/prep-sessions/" + firstId, 200)
            .required("status").asString()).isEqualTo("ACTIVE");
        assertThat(ledgerRows(owner, "LIVE_SCENE"))
            .allSatisfy(row -> assertThat(row.getStatus()).isEqualTo("CANCELLED"));
        assertThat(analysisPublications(firstId)).isEmpty();
        assertThat(analysisPublications(secondId)).isEmpty();
    }

    @Test
    void audioStreamEndEventForwardsRealtimeInputWithoutChangingSessionState() throws Exception {
        Session owner = devLogin("voice_stream_end_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            client.sendText("{\"type\":\"audio_stream_end\",\"ignored\":\"value\"}");
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, Duration.ofSeconds(5));
            LiveFrame endFrame = GEMINI.liveFrames("realtimeInput").getFirst();
            assertThat(endFrame.json().at("/realtimeInput/audioStreamEnd").asBoolean()).isTrue();
            assertThat(endFrame.json().at("/realtimeInput/audio").isMissingNode()).isTrue();
            assertThat(endFrame.audioBytes()).isZero();

            assertThat(client.pollEvent(Duration.ofMillis(200))).isNull();

            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 2, Duration.ofSeconds(5));
            assertThat(GEMINI.liveFrames("realtimeInput").get(1).audioBytes()).isEqualTo(640);

            JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
            assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
            assertThat(stored.required("transcript").required("turns").isEmpty()).isTrue();
            assertThat(ledgerCount(owner, "LIVE_SCENE")).isZero();
            client.sendClose();
        }
        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        assertThat(ledgerRows(owner, "LIVE_SCENE").getFirst().getStatus()).isEqualTo("CANCELLED");
    }

    @Test
    void abruptCloseRecordsSingleCancelledLedgerWithUsageAndKeepsSceneActive() throws Exception {
        Session owner = devLogin("voice_abrupt_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        GEMINI.liveSetAutoSetupComplete(false);
        GEMINI.enqueueLiveMessages(
            "setup",
            GeminiStubServer.liveUsageMetadata(45, 12),
            GeminiStubServer.liveSetupComplete()
        );

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");
            GEMINI.awaitLiveFrame("setup", Duration.ofSeconds(5));
            client.abort();
        }

        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        await("upstream closed", () -> GEMINI.liveOpenConnectionCount() == 0);
        Thread.sleep(300);

        assertThat(ledgerCount(owner, "LIVE_SCENE")).isOne();
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getUserId()).isEqualTo(owner.userId());
        assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
        assertThat(row.getOperationType()).isEqualTo("LIVE_SCENE");
        assertThat(row.getModel()).isEqualTo("gemini-3.8-live");
        assertThat(row.getPromptVersion()).isEqualTo("live_scene_v1");
        assertThat(row.getStatus()).isEqualTo("CANCELLED");
        assertThat(row.getInputTokens()).isEqualTo(45);
        assertThat(row.getOutputTokens()).isEqualTo(12);
        assertThat(row.getAudioSeconds()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(row.getLatencyMs()).isGreaterThanOrEqualTo(0);
        JsonNode meta = metadata(row);
        assertThat(meta.required("schema_version").asInt()).isOne();
        assertThat(meta.required("character_id").asString()).isEqualTo(character.toString());
        assertThat(meta.required("resumptions").asInt()).isZero();
        assertThat(meta.required("skipped_analysis").asBoolean()).isTrue();

        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(stored.required("completedAt").isNull()).isTrue();
        assertThat(stored.required("promptVersion").asString()).isEqualTo("live_scene_v1");
        assertThat(stored.required("transcript").required("turns").isEmpty()).isTrue();
        assertThat(analysisPublications(sessionId)).isEmpty();
        assertThat(GEMINI.liveConnectionCount()).isOne();
    }
}
