package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.VoiceWsTestClient;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class VoiceResumptionIntegrationTest extends AbstractVoiceIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final LoreEntries LORE = LoreEntries.LORE_ENTRIES;

    @Test
    void proactiveGoAwayReconnectsWithHandleKeepsClientAndDoesNotAddLedgerRows() throws Exception {
        Session owner = devLogin("voice_resume_goaway_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());
        GEMINI.enqueueLiveScenario("live_goaway_resumption");

        try (VoiceWsTestClient client = connectVoiceEventually(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.awaitLiveConnectionCount(2, TIMEOUT);
            GEMINI.awaitLiveFrameCount("setup", 2, TIMEOUT);

            assertThat(client.nextStatus()).isEqualTo("live");
            JsonNode delta = client.nextMessage();
            assertThat(delta.required("type").asString()).isEqualTo("transcript_delta");
            assertThat(delta.required("role").asString()).isEqualTo("DIRECTOR");
            assertThat(delta.required("text").asString()).isNotBlank();
            assertThat(delta.required("final").asBoolean()).isTrue();

            var setups = GEMINI.liveFrames("setup");
            assertThat(setups).hasSizeGreaterThanOrEqualTo(2);
            assertThat(setups.get(0).json().at("/setup/sessionResumption/handle").isMissingNode()).isTrue();
            assertThat(setups.get(1).json().at("/setup/sessionResumption/handle").asString())
                .isEqualTo("handle-live-1");

            await("old upstream closed after swap", () -> GEMINI.liveOpenConnectionCount() == 1);
            assertThat(ledgerCount(owner, "LIVE_SCENE")).isZero();

            client.sendBinary(new byte[640]);
            await("realtimeInput on replacement connection", () -> GEMINI.liveFrames("realtimeInput").stream()
                .anyMatch(frame -> frame.connectionId() == 2));

            client.sendClose();
        }

        await("single ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        Thread.sleep(300);
        assertThat(ledgerCount(owner, "LIVE_SCENE")).isOne();
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("CANCELLED");
        assertThat(row.getInputTokens()).isEqualTo(200);
        assertThat(row.getOutputTokens()).isEqualTo(18);
        assertThat(row.getAudioSeconds()).isEqualByComparingTo("0.02");
        JsonNode meta = metadata(row);
        assertThat(meta.required("resumptions").asInt()).isOne();
        assertThat(meta.required("skipped_analysis").asBoolean()).isTrue();

        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
        JsonNode turns = stored.required("transcript").required("turns");
        assertThat(turns).hasSize(1);
        assertThat(turns.get(0).required("role").asString()).isEqualTo("DIRECTOR");
    }

    @Test
    void upstreamCloseReconnectsWithHandleReportsStatusesAndKeepsTranscriptUnique() throws Exception {
        Session owner = devLogin("voice_resume_drop_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoiceEventually(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages("setup",
                GeminiStubServer.liveInputTranscription("Продолжаем", true));
            GEMINI.enqueueLiveScenario(JSON.readTree("""
                {"steps":[{"trigger":"realtimeInput","send":[
                  {"sessionResumptionUpdate":{"newHandle":"handle-drop-1","handle":"handle-drop-1","resumable":true}}
                ],"action":"close","code":1000,"reason":"restart"}]}
                """));

            client.sendBinary(new byte[640]);
            assertThat(client.nextStatus()).isEqualTo("reconnecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.awaitLiveFrameCount("setup", 2, TIMEOUT);
            var setups = GEMINI.liveFrames("setup");
            assertThat(setups.get(1).json().at("/setup/sessionResumption/handle").asString())
                .isEqualTo("handle-drop-1");

            JsonNode delta = client.nextMessage();
            assertThat(delta.required("type").asString()).isEqualTo("transcript_delta");
            assertThat(delta.required("role").asString()).isEqualTo("PLAYER");
            assertThat(delta.required("text").asString()).isEqualTo("Продолжаем");
            assertThat(delta.required("final").asBoolean()).isTrue();

            client.sendClose();
        }

        await("single ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        Thread.sleep(300);
        assertThat(ledgerCount(owner, "LIVE_SCENE")).isOne();
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("CANCELLED");
        assertThat(metadata(row).required("resumptions").asInt()).isOne();
        assertThat(GEMINI.liveConnectionCount()).isEqualTo(2);
        assertThat(GEMINI.liveHandshakeAttempts()).hasSize(2);

        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
        JsonNode turns = stored.required("transcript").required("turns");
        assertThat(turns).hasSize(1);
        assertThat(turns.get(0).required("content").asString()).isEqualTo("Продолжаем");
    }

    @Test
    void exhaustedReconnectBudgetInCoachSavesPausedTranscriptAndSingleErrorLedger() throws Exception {
        Session owner = devLogin("voice_resume_exhaust_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoiceEventually(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            client.sendText("{\"type\":\"mode_switch\",\"mode\":\"COACH\"}");
            GEMINI.awaitLiveFrameCount("contextUpdate", 1, TIMEOUT);
            assertThat(client.nextMessage().required("mode").asString()).isEqualTo("COACH");
            assertThat(client.nextStatus()).isEqualTo("coach");

            GEMINI.liveFailHandshakesAfter(1, 503);
            GEMINI.enqueueLiveScenario(JSON.readTree("""
                {"steps":[{"trigger":"realtimeInput","send":[
                  {"serverContent":{"inputTranscription":{"text":"Стоп, пауза.","finished":true}}}
                ],"action":"close","code":1000,"reason":"restart"}]}
                """));

            long started = System.nanoTime();
            client.sendBinary(new byte[640]);
            JsonNode delta = client.nextMessage();
            assertThat(delta.required("role").asString()).isEqualTo("PLAYER");
            assertThat(client.nextStatus()).isEqualTo("reconnecting");
            assertThat(client.nextStatus()).isEqualTo("error");
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertThat(elapsedMs).isGreaterThanOrEqualTo(1500L);
            assertThat(client.awaitClosed(TIMEOUT)).isEqualTo(1011);
        }

        await("single error ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        Thread.sleep(300);
        assertThat(ledgerCount(owner, "LIVE_SCENE")).isOne();
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("ERROR");
        JsonNode meta = metadata(row);
        assertThat(meta.required("resumptions").asInt()).isZero();
        assertThat(meta.required("skipped_analysis").asBoolean()).isTrue();

        assertThat(GEMINI.liveHandshakeAttempts()).hasSize(4);
        assertThat(GEMINI.liveConnectionCount()).isOne();
        assertThat(GEMINI.liveOpenConnectionCount()).isZero();

        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("status").asString()).isEqualTo("PAUSED");
        JsonNode turns = stored.required("transcript").required("turns");
        assertThat(turns).hasSize(1);
        assertThat(turns.get(0).required("content").asString()).isEqualTo("Стоп, пауза.");
        assertThat(stored.required("completedAt").isNull()).isTrue();
        assertThat(analysisPublications(sessionId)).isEmpty();
    }

    @Test
    void fallbackWithoutHandleRestoresActorInstructionIncludingLoreBlock() throws Exception {
        Session owner = devLogin("voice_resume_fallback_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        insertLore(campaign, UUID.randomUUID(), "Архивная стража",
            "Архивная стража хранит клятву и помнит древние имена.");
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoiceEventually(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages("realtimeInput",
                GeminiStubServer.liveLookupLoreCall("call-lore-1", "стража"));
            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("toolResponse", 1, TIMEOUT);
            GEMINI.awaitLiveFrameCount("contextUpdate", 1, TIMEOUT);
            await("lore ledger row", () -> ledgerCount(owner, "LORE_LOOKUP") == 1);

            GEMINI.enqueueLiveScenario(JSON.readTree("""
                {"steps":[{"trigger":"realtimeInput","send":[
                  {"sessionResumptionUpdate":{"newHandle":"handle-ignored","handle":"handle-ignored","resumable":false}},
                  {"serverContent":{"inputTranscription":{"text":"Новая реплика.","finished":true}}}
                ],"action":"close","code":1000,"reason":"restart"}]}
                """));

            client.sendBinary(new byte[640]);
            JsonNode delta = client.nextMessage();
            assertThat(delta.required("type").asString()).isEqualTo("transcript_delta");
            assertThat(delta.required("role").asString()).isEqualTo("PLAYER");
            assertThat(client.nextStatus()).isEqualTo("reconnecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.awaitLiveFrameCount("setup", 2, TIMEOUT);
            JsonNode secondSetup = GEMINI.liveFrames("setup").get(1).json();
            assertThat(secondSetup.at("/setup/sessionResumption/handle").isMissingNode()).isTrue();
            String instruction = secondSetup.at("/setup/systemInstruction/parts/0/text").asString();
            assertThat(instruction).contains("live_scene_v1");
            assertThat(instruction).contains("### Lore: Архивная стража");

            client.sendClose();
        }

        await("single ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("CANCELLED");
        assertThat(metadata(row).required("resumptions").asInt()).isOne();
    }

    @Test
    void clientCloseDuringReconnectCancelsRemainingAttemptsWithSingleCancelledLedger() throws Exception {
        Session owner = devLogin("voice_resume_cancel_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoiceEventually(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.liveFailHandshakesAfter(1, 503);
            GEMINI.enqueueLiveClose("realtimeInput", 1000, "restart");
            client.sendBinary(new byte[640]);
            assertThat(client.nextStatus()).isEqualTo("reconnecting");
            client.sendClose();
        }

        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        Thread.sleep(900);
        assertThat(ledgerCount(owner, "LIVE_SCENE")).isOne();
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("CANCELLED");
        JsonNode meta = metadata(row);
        assertThat(meta.required("resumptions").asInt()).isZero();
        assertThat(meta.required("skipped_analysis").asBoolean()).isTrue();
        assertThat(GEMINI.liveHandshakeAttempts()).hasSize(1);
        assertThat(GEMINI.liveConnectionCount()).isOne();

        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(analysisPublications(sessionId)).isEmpty();
    }

    @Test
    void initialUpstreamFailureRecordsSingleErrorLedger() throws Exception {
        Session owner = devLogin("voice_resume_initial_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());
        GEMINI.liveFailNextHandshakes(1, 503);

        try (VoiceWsTestClient client = connectVoiceEventually(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("error");
            assertThat(client.awaitClosed(TIMEOUT)).isEqualTo(1011);
        }

        await("single error ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        Thread.sleep(400);
        assertThat(ledgerCount(owner, "LIVE_SCENE")).isOne();
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("ERROR");
        JsonNode meta = metadata(row);
        assertThat(meta.required("resumptions").asInt()).isZero();
        assertThat(meta.required("skipped_analysis").asBoolean()).isTrue();
        assertThat(GEMINI.liveHandshakeAttempts()).hasSize(1);
        assertThat(GEMINI.liveConnectionCount()).isZero();

        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(stored.required("transcript").required("turns").isEmpty()).isTrue();
        assertThat(analysisPublications(sessionId)).isEmpty();
    }

    private void insertLore(UUID campaignId, UUID id, String title, String content) {
        dsl.insertInto(LORE)
            .set(LORE.ID, id)
            .set(LORE.CAMPAIGN_ID, campaignId)
            .set(LORE.ENTRY_TYPE, "LOCATION")
            .set(LORE.TITLE, title)
            .set(LORE.CONTENT, content)
            .set(LORE.TAGS, new String[0])
            .set(LORE.PINNED, false)
            .execute();
    }
}
