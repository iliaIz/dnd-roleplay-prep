package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.VoiceWsTestClient;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class VoiceLookupLoreIntegrationTest extends AbstractVoiceIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final LoreEntries LORE = LoreEntries.LORE_ENTRIES;

    @Test
    void lookupLoreSendsToolResponseAndContextUpdateWithScopedDedupedLedger() throws Exception {
        Session owner = devLogin("voice_lookup_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        insertLore(campaign, UUID.randomUUID(), "Архивная стража",
            "Архивная стража хранит клятву и помнит древние имена.");
        insertLore(campaign, UUID.randomUUID(), "Северная башня",
            "Северная башня закрыта на ночь.");
        UUID foreignCampaign = createCampaign(owner, "Otherland");
        insertLore(foreignCampaign, UUID.randomUUID(), "Чужая стража",
            "Чужая стража не должна попасть в ответ.");
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages("realtimeInput",
                GeminiStubServer.liveLookupLoreCall("call-lore-1", "стража"));
            GEMINI.enqueueLiveMessages("realtimeInput",
                GeminiStubServer.liveLookupLoreCall("call-lore-2", "стража"));

            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("toolResponse", 1, TIMEOUT);
            GEMINI.awaitLiveFrameCount("contextUpdate", 1, TIMEOUT);

            GeminiStubServer.LiveFrame toolResponse = GEMINI.liveFrames("toolResponse").getFirst();
            assertThat(toolResponse.json().at("/toolResponse/functionResponses/0/id").asString())
                .isEqualTo("call-lore-1");
            assertThat(toolResponse.json().at("/toolResponse/functionResponses/0/name").asString())
                .isEqualTo("lookup_lore");
            String output = toolResponse.json()
                .at("/toolResponse/functionResponses/0/response/output").asString();
            assertThat(output).contains("Архивная стража");
            assertThat(output).doesNotContain("Чужая стража");

            String firstInstruction = contextUpdateText(GEMINI.liveFrames("contextUpdate").getFirst());
            assertThat(firstInstruction).contains("live_scene_v1");
            assertThat(firstInstruction).contains("Core Identity");
            assertThat(firstInstruction).contains("### Lore: Архивная стража");
            assertThat(firstInstruction).doesNotContain("Чужая стража");
            assertThat(loreBlock(firstInstruction).length()).isLessThanOrEqualTo(1200);

            await("first lore ledger row", () -> ledgerCount(owner, "LORE_LOOKUP") == 1);
            AiUsageLedgerRecord firstRow = ledgerRows(owner, "LORE_LOOKUP").getFirst();
            assertThat(firstRow.getStatus()).isEqualTo("SUCCESS");
            assertThat(firstRow.getPrepSessionId()).isEqualTo(sessionId);
            assertThat(firstRow.getModel()).isEqualTo("gemini-3.8-live");
            assertThat(firstRow.getPromptVersion()).isEqualTo("live_scene_v1");
            assertThat(firstRow.getInputTokens()).isZero();
            assertThat(firstRow.getOutputTokens()).isZero();
            assertThat(firstRow.getAudioSeconds()).isEqualByComparingTo("0");
            assertThat(firstRow.getLatencyMs()).isGreaterThanOrEqualTo(0);
            JsonNode metadata = metadata(firstRow);
            assertThat(metadata.required("schema_version").asInt()).isOne();
            assertThat(metadata.required("character_id").asString()).isEqualTo(character.toString());
            assertThat(firstRow.getMetadata().data()).doesNotContain("стража");

            client.sendBinary(new byte[620]);
            GEMINI.awaitLiveFrameCount("toolResponse", 2, TIMEOUT);
            GEMINI.awaitLiveFrameCount("contextUpdate", 2, TIMEOUT);
            await("second lore ledger row", () -> ledgerCount(owner, "LORE_LOOKUP") == 2);
            assertThat(ledgerRows(owner, "LORE_LOOKUP"))
                .allSatisfy(row -> assertThat(row.getStatus()).isEqualTo("SUCCESS"));

            String secondInstruction = contextUpdateText(GEMINI.liveFrames("contextUpdate").get(1));
            assertThat(loreBlock(secondInstruction)).containsOnlyOnce("### Lore: Архивная стража");
            assertThat(loreBlock(secondInstruction).length()).isLessThanOrEqualTo(1200);
            JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
            assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
            assertThat(GEMINI.requestCount()).isZero();
        }
    }

    @Test
    void cancelledToolCallSendsNoResponseOrContextUpdateAndRecordsCancelled() throws Exception {
        Session owner = devLogin("voice_lookup_cancel_owner");
        UUID campaign = createCampaign(owner, "Mistfall");
        UUID character = createCharacter(owner, campaign);
        insertLore(campaign, UUID.randomUUID(), "Архивная стража",
            "Архивная стража хранит клятву.");
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages("realtimeInput",
                GeminiStubServer.liveLookupLoreCall("call-cancel-1", "стража"),
                GeminiStubServer.liveToolCallCancellation("call-cancel-1"));

            client.sendBinary(new byte[640]);
            await("cancelled lore ledger row", () -> ledgerCount(owner, "LORE_LOOKUP") == 1);
            Thread.sleep(300);

            AiUsageLedgerRecord row = ledgerRows(owner, "LORE_LOOKUP").getFirst();
            assertThat(row.getStatus()).isEqualTo("CANCELLED");
            assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
            assertThat(GEMINI.liveFrames("toolResponse")).isEmpty();
            assertThat(GEMINI.liveFrames("contextUpdate")).isEmpty();
        }
    }

    @Test
    void failedSearchRecordsErrorAndSendsAbsenceToolResponse() throws Exception {
        Session owner = devLogin("voice_lookup_error_owner");
        UUID campaign = createCampaign(owner, "Emberfall");
        UUID character = createCharacter(owner, campaign);
        insertLore(campaign, UUID.randomUUID(), "Архивная стража",
            "Архивная стража хранит клятву.");
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages("realtimeInput",
                GeminiStubServer.liveLookupLoreCall("call-err-1", "стража" + (char) 0));

            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("toolResponse", 1, TIMEOUT);
            await("error lore ledger row", () -> ledgerCount(owner, "LORE_LOOKUP") == 1);

            GeminiStubServer.LiveFrame toolResponse = GEMINI.liveFrames("toolResponse").getFirst();
            assertThat(toolResponse.json().at("/toolResponse/functionResponses/0/id").asString())
                .isEqualTo("call-err-1");
            assertThat(toolResponse.json().at("/toolResponse/functionResponses/0/response/output").asString())
                .isNotBlank();
            AiUsageLedgerRecord row = ledgerRows(owner, "LORE_LOOKUP").getFirst();
            assertThat(row.getStatus()).isEqualTo("ERROR");
            assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
            assertThat(GEMINI.liveFrames("contextUpdate")).isEmpty();
            assertThat(GEMINI.requestCount()).isZero();
        }
    }

    @Test
    void coachLookupKeepsLoreBlockAndAppliesItOnReturnToActor() throws Exception {
        Session owner = devLogin("voice_lookup_coach_owner");
        UUID campaign = createCampaign(owner, "Ashfall");
        UUID character = createCharacter(owner, campaign);
        insertLore(campaign, UUID.randomUUID(), "Архивная стража",
            "Архивная стража хранит клятву.");
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            client.sendText("{\"type\":\"mode_switch\",\"mode\":\"COACH\"}");
            GEMINI.awaitLiveFrameCount("contextUpdate", 1, TIMEOUT);
            assertThat(client.nextMessage().required("mode").asString()).isEqualTo("COACH");
            assertThat(client.nextStatus()).isEqualTo("coach");

            GEMINI.enqueueLiveMessages("realtimeInput",
                GeminiStubServer.liveLookupLoreCall("call-coach-1", "стража"));
            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("toolResponse", 1, TIMEOUT);
            await("coach lore ledger row", () -> ledgerCount(owner, "LORE_LOOKUP") == 1);
            assertThat(ledgerRows(owner, "LORE_LOOKUP").getFirst().getStatus()).isEqualTo("SUCCESS");
            assertThat(GEMINI.liveFrames("contextUpdate")).hasSize(1);

            client.sendText("{\"type\":\"mode_switch\",\"mode\":\"ACTOR\"}");
            GEMINI.awaitLiveFrameCount("contextUpdate", 2, TIMEOUT);
            assertThat(client.nextMessage().required("mode").asString()).isEqualTo("ACTOR");
            assertThat(client.nextStatus()).isEqualTo("live");
            String actorInstruction = contextUpdateText(GEMINI.liveFrames("contextUpdate").get(1));
            assertThat(actorInstruction).contains("live_scene_v1");
            assertThat(actorInstruction).contains("### Lore: Архивная стража");
            assertThat(loreBlock(actorInstruction).length()).isLessThanOrEqualTo(1200);
        }
    }

    @Test
    void synthesizesUniqueNonBlankIdsForLookupLoreCallsWithoutOrBlankId() throws Exception {
        Session owner = devLogin("voice_lookup_synthetic_owner");
        UUID campaign = createCampaign(owner, "Nightfall");
        UUID character = createCharacter(owner, campaign);
        insertLore(campaign, UUID.randomUUID(), "Архивная стража",
            "Архивная стража хранит клятву.");
        UUID sessionId = UUID.fromString(
            createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages("realtimeInput",
                GeminiStubServer.liveLookupLoreCallWithoutId("стража"),
                GeminiStubServer.liveLookupLoreCallWithBlankId("стража"));

            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("toolResponse", 1, TIMEOUT);
            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("toolResponse", 2, TIMEOUT);
            GEMINI.awaitLiveFrameCount("contextUpdate", 2, TIMEOUT);

            List<GeminiStubServer.LiveFrame> responses = GEMINI.liveFrames("toolResponse");
            assertThat(responses).hasSize(2);
            String firstId = responses.get(0).json()
                .at("/toolResponse/functionResponses/0/id").asString();
            String secondId = responses.get(1).json()
                .at("/toolResponse/functionResponses/0/id").asString();
            assertThat(firstId).isNotBlank();
            assertThat(secondId).isNotBlank();
            assertThat(firstId).isNotEqualTo(secondId);
            for (GeminiStubServer.LiveFrame frame : responses) {
                JsonNode functionResponse = frame.json().at("/toolResponse/functionResponses/0");
                assertThat(functionResponse.propertyNames()).containsExactlyInAnyOrder("id", "name", "response");
                assertThat(functionResponse.at("/name").asString()).isEqualTo("lookup_lore");
                assertThat(functionResponse.at("/response/output").asString()).contains("Архивная стража");
            }
            await("synthetic id lore ledger rows", () -> ledgerCount(owner, "LORE_LOOKUP") == 2);
            assertThat(ledgerRows(owner, "LORE_LOOKUP"))
                .allSatisfy(row -> assertThat(row.getStatus()).isEqualTo("SUCCESS"));
            assertThat(GEMINI.requestCount()).isZero();
        }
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

    private static String contextUpdateText(GeminiStubServer.LiveFrame frame) {
        return frame.json()
            .required("contextUpdate")
            .required("systemInstruction")
            .required("parts")
            .get(0)
            .required("text")
            .asString();
    }

    private static String loreBlock(String instruction) {
        int index = instruction.indexOf("### Lore: ");
        return index < 0 ? "" : instruction.substring(index);
    }
}
