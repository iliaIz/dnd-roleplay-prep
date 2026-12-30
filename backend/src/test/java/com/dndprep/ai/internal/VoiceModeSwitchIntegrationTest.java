package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.VoiceWsTestClient;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class VoiceModeSwitchIntegrationTest extends AbstractVoiceIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Test
    void modeSwitchSendsContextUpdatesAndConfirmsModesWithoutTouchingSessionOrLedger() throws Exception {
        Session owner = devLogin("voice_mode_switch_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            client.sendText("{\"type\":\"mode_switch\",\"mode\":\"COACH\"}");
            GEMINI.awaitLiveFrameCount("contextUpdate", 1, TIMEOUT);
            JsonNode coachEvent = awaitMessage(client, "mode_switch");
            assertThat(coachEvent.required("mode").asString()).isEqualTo("COACH");
            assertThat(client.nextStatus()).isEqualTo("coach");

            String coachInstruction = contextUpdateText(GEMINI.liveFrames("contextUpdate").getFirst());
            assertThat(coachInstruction).contains("coach_pause_v1");
            assertThat(coachInstruction).contains("Core Identity");
            assertThat(coachInstruction).contains("Keep the oath");
            assertThat(coachInstruction).doesNotContain("live_scene_v1");

            JsonNode paused = get(owner, base + "/prep-sessions/" + sessionId, 200);
            assertThat(paused.required("status").asString()).isEqualTo("ACTIVE");
            assertThat(ledgerCount(owner, "LIVE_SCENE")).isZero();

            client.sendText("{\"type\":\"mode_switch\",\"mode\":\"ACTOR\"}");
            GEMINI.awaitLiveFrameCount("contextUpdate", 2, TIMEOUT);
            JsonNode actorEvent = awaitMessage(client, "mode_switch");
            assertThat(actorEvent.required("mode").asString()).isEqualTo("ACTOR");
            assertThat(client.nextStatus()).isEqualTo("live");

            String actorInstruction = contextUpdateText(GEMINI.liveFrames("contextUpdate").get(1));
            assertThat(actorInstruction).contains("live_scene_v1");
            assertThat(actorInstruction).contains("Core Identity");
            assertThat(actorInstruction).contains("Keep the oath");

            JsonNode active = get(owner, base + "/prep-sessions/" + sessionId, 200);
            assertThat(active.required("status").asString()).isEqualTo("ACTIVE");
            assertThat(ledgerCount(owner, "LIVE_SCENE")).isZero();
            assertThat(GEMINI.liveFrames("contextUpdate")).hasSize(2);
        }
    }

    @Test
    void invalidModeSwitchIsIgnoredAndSessionContinues() throws Exception {
        Session owner = devLogin("voice_mode_switch_invalid_owner");
        UUID campaign = createCampaign(owner, "Mistfall");
        UUID character = createCharacter(owner, campaign);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            client.sendText("{\"type\":\"mode_switch\",\"mode\":\"NARRATOR\"}");
            client.sendText("{\"type\":\"mode_switch\",\"mode\":\"coach\"}");
            client.sendText("{\"type\":\"mode_switch\"}");
            client.sendText("{\"type\":\"mode_switch\",\"mode\":42}");
            client.sendText("{\"type\":\"mode_switch\"");

            GEMINI.enqueueLiveMessages(
                "realtimeInput",
                GeminiStubServer.liveInputTranscription("Я продолжаю сцену.", true),
                GeminiStubServer.liveTurnComplete()
            );
            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, TIMEOUT);

            JsonNode delta = awaitMessage(client, "transcript_delta");
            assertThat(delta.required("role").asString()).isEqualTo("PLAYER");
            assertThat(delta.required("text").asString()).isEqualTo("Я продолжаю сцену.");
            assertThat(GEMINI.liveFrames("contextUpdate")).isEmpty();
            assertThat(ledgerCount(owner, "LIVE_SCENE")).isZero();
        }
    }

    @Test
    void abruptClosePausesInCoachAndKeepsActiveInActorWithSingleCancelledLedger() throws Exception {
        Session coachOwner = devLogin("voice_mode_coach_abort_owner");
        UUID coachCampaign = createCampaign(coachOwner, "Emberfall");
        UUID coachCharacter = createCharacter(coachOwner, coachCampaign);
        String coachBase = characterBase(coachCampaign, coachCharacter);
        UUID coachSession = UUID.fromString(
            createVoiceScene(coachOwner, coachCampaign, coachCharacter).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(coachOwner, coachSession)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");
            client.sendText("{\"type\":\"mode_switch\",\"mode\":\"COACH\"}");
            awaitMessage(client, "mode_switch");
            assertThat(client.nextStatus()).isEqualTo("coach");

            GEMINI.enqueueLiveMessages(
                "realtimeInput",
                GeminiStubServer.liveOutputTranscription("Совет режиссёра перед паузой.", true),
                GeminiStubServer.liveTurnComplete()
            );
            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, TIMEOUT);
            awaitMessage(client, "transcript_delta");
            client.abort();
        }

        await("coach cancelled ledger", () -> ledgerCount(coachOwner, "LIVE_SCENE") == 1);
        await("coach session paused", () -> "PAUSED".equals(
            get(coachOwner, coachBase + "/prep-sessions/" + coachSession, 200).required("status").asString()));
        Thread.sleep(200);
        assertThat(ledgerCount(coachOwner, "LIVE_SCENE")).isOne();
        assertThat(ledgerRows(coachOwner, "LIVE_SCENE").getFirst().getStatus()).isEqualTo("CANCELLED");
        JsonNode coachStored = get(coachOwner, coachBase + "/prep-sessions/" + coachSession, 200);
        assertThat(coachStored.required("status").asString()).isEqualTo("PAUSED");
        JsonNode coachTurns = coachStored.required("transcript").required("turns");
        assertThat(coachTurns).hasSize(1);
        assertThat(coachTurns.get(0).required("role").asString()).isEqualTo("DIRECTOR");

        Session actorOwner = devLogin("voice_mode_actor_abort_owner");
        UUID actorCampaign = createCampaign(actorOwner, "Ashfall");
        UUID actorCharacter = createCharacter(actorOwner, actorCampaign);
        String actorBase = characterBase(actorCampaign, actorCharacter);
        UUID actorSession = UUID.fromString(
            createVoiceScene(actorOwner, actorCampaign, actorCharacter).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(actorOwner, actorSession)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");
            client.abort();
        }

        await("actor cancelled ledger", () -> ledgerCount(actorOwner, "LIVE_SCENE") == 1);
        await("actor session active", () -> "ACTIVE".equals(
            get(actorOwner, actorBase + "/prep-sessions/" + actorSession, 200).required("status").asString()));
        Thread.sleep(200);
        assertThat(ledgerCount(actorOwner, "LIVE_SCENE")).isOne();
        assertThat(ledgerRows(actorOwner, "LIVE_SCENE").getFirst().getStatus()).isEqualTo("CANCELLED");
        assertThat(get(actorOwner, actorBase + "/prep-sessions/" + actorSession, 200)
            .required("status").asString()).isEqualTo("ACTIVE");
    }

    private JsonNode awaitMessage(VoiceWsTestClient client, String type) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new AssertionError("Timed out waiting for " + type);
            }
            VoiceWsTestClient.Inbound event = client.nextEvent(Duration.ofNanos(remaining));
            if (event.isBinary()) {
                continue;
            }
            JsonNode node = JSON.readTree(event.text());
            JsonNode nodeType = node.get("type");
            if (nodeType != null && type.equals(nodeType.asString())) {
                return node;
            }
        }
    }

    private static String contextUpdateText(GeminiStubServer.LiveFrame frame) {
        return frame.json()
            .required("contextUpdate")
            .required("systemInstruction")
            .required("parts")
            .get(0)
            .required("text")
            .asString();
    }
}
