package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.GeminiStubServer.LiveFrame;
import com.dndprep.VoiceWsTestClient;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class VoiceAudioStreamIntegrationTest extends AbstractVoiceIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Test
    void streamsAudioBothDirectionsAggregatesTranscriptAndRecordsAudioSeconds() throws Exception {
        Session owner = devLogin("voice_audio_stream_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        byte[] downstreamPcm = new byte[1920];
        for (int i = 0; i < downstreamPcm.length; i++) {
            downstreamPcm[i] = (byte) (i % 127);
        }
        GEMINI.enqueueLiveMessages(
            "realtimeInput",
            GeminiStubServer.liveAudioServerContent(downstreamPcm),
            GeminiStubServer.liveUsageMetadata(120, 40),
            GeminiStubServer.liveInputTranscription("Добрый вечер, ", false),
            GeminiStubServer.liveInputTranscription("стражник.", true),
            GeminiStubServer.liveOutputTranscription("Кто ", false),
            GeminiStubServer.liveOutputTranscription("идёт?", true),
            GeminiStubServer.liveTurnComplete()
        );

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            byte[] upstreamFrame = new byte[640];
            Arrays.fill(upstreamFrame, (byte) 7);
            for (int i = 0; i < 3; i++) {
                client.sendBinary(upstreamFrame);
            }
            GEMINI.awaitLiveFrameCount("realtimeInput", 3, TIMEOUT);
            List<LiveFrame> upstreamFrames = GEMINI.liveFrames("realtimeInput");
            assertThat(upstreamFrames).hasSize(3);
            for (LiveFrame frame : upstreamFrames) {
                assertThat(frame.audioBytes()).isEqualTo(640);
                assertThat(frame.json().at("/realtimeInput/audio/mimeType").asString())
                    .isEqualTo("audio/pcm;rate=16000");
                byte[] decoded = Base64.getDecoder().decode(
                    frame.json().at("/realtimeInput/audio/data").asString());
                assertThat(decoded).containsExactly(upstreamFrame);
            }

            List<byte[]> audioFrames = new ArrayList<>();
            List<JsonNode> deltas = new ArrayList<>();
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (audioFrames.size() < 2 || deltas.size() < 4) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new AssertionError("Timed out waiting for audio and transcript events");
                }
                VoiceWsTestClient.Inbound event = client.nextEvent(Duration.ofNanos(remaining));
                if (event.isBinary()) {
                    audioFrames.add(event.binary());
                    continue;
                }
                JsonNode node = JSON.readTree(event.text());
                JsonNode type = node.get("type");
                if (type != null && "transcript_delta".equals(type.asString())) {
                    deltas.add(node);
                }
            }

            assertThat(audioFrames).hasSize(2);
            assertThat(audioFrames.get(0)).hasSize(960);
            assertThat(audioFrames.get(1)).hasSize(960);
            assertThat(audioFrames.get(0))
                .containsExactly(Arrays.copyOfRange(downstreamPcm, 0, 960));
            assertThat(audioFrames.get(1))
                .containsExactly(Arrays.copyOfRange(downstreamPcm, 960, 1920));

            assertDelta(deltas.get(0), "PLAYER", "Добрый вечер, ", false);
            assertDelta(deltas.get(1), "PLAYER", "стражник.", true);
            assertDelta(deltas.get(2), "DIRECTOR", "Кто ", false);
            assertDelta(deltas.get(3), "DIRECTOR", "идёт?", true);

            client.sendClose();
        }

        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("CANCELLED");
        assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
        assertThat(row.getInputTokens()).isEqualTo(120);
        assertThat(row.getOutputTokens()).isEqualTo(40);
        assertThat(row.getAudioSeconds()).isEqualByComparingTo(new BigDecimal("0.06"));
        assertThat(metadata(row).required("skipped_analysis").asBoolean()).isTrue();

        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
        JsonNode turns = stored.required("transcript").required("turns");
        assertThat(turns).hasSize(2);
        assertThat(turns.get(0).required("role").asString()).isEqualTo("PLAYER");
        assertThat(turns.get(0).required("content").asString()).isEqualTo("Добрый вечер, стражник.");
        assertThat(turns.get(1).required("role").asString()).isEqualTo("DIRECTOR");
        assertThat(turns.get(1).required("content").asString()).isEqualTo("Кто идёт?");
    }

    @Test
    void interruptedClearsQueueFinalizesTurnAndSendsOneBargeInPerSignal() throws Exception {
        Session owner = devLogin("voice_audio_interrupt_owner");
        UUID campaign = createCampaign(owner, "Mistfall");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages(
                "realtimeInput",
                GeminiStubServer.liveInputTranscription("Стражник, ", false)
            );
            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, TIMEOUT);
            JsonNode delta = nextEventOfType(client, "transcript_delta", TIMEOUT);
            assertDelta(delta, "PLAYER", "Стражник, ", false);

            assertThat(GEMINI.sendLiveMessage(GeminiStubServer.liveInterrupted())).isTrue();
            JsonNode bargeIn = nextEventOfType(client, "barge_in", TIMEOUT);
            assertThat(bargeIn.required("type").asString()).isEqualTo("barge_in");
            assertThat(client.pollEvent(Duration.ofMillis(300))).isNull();

            assertThat(GEMINI.sendLiveMessage(GeminiStubServer.liveInterrupted())).isTrue();
            nextEventOfType(client, "barge_in", TIMEOUT);
            assertThat(client.pollEvent(Duration.ofMillis(300))).isNull();

            client.sendClose();
        }

        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        assertThat(ledgerRows(owner, "LIVE_SCENE").getFirst().getStatus()).isEqualTo("CANCELLED");
        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(stored.required("status").asString()).isEqualTo("ACTIVE");
        JsonNode turns = stored.required("transcript").required("turns");
        assertThat(turns).hasSize(1);
        assertThat(turns.get(0).required("role").asString()).isEqualTo("PLAYER");
        assertThat(turns.get(0).required("content").asString()).isEqualTo("Стражник,");
    }

    @Test
    void invalidBinaryFrameClosesWith1003AndIsNotCountedInAudioSeconds() throws Exception {
        Session owner = devLogin("voice_audio_invalid_owner");
        UUID campaign = createCampaign(owner, "Ashvale");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, TIMEOUT);

            client.sendBinary(new byte[641]);
            assertThat(client.awaitClosed(TIMEOUT)).isEqualTo(1003);
        }

        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        await("upstream closed", () -> GEMINI.liveOpenConnectionCount() == 0);
        Thread.sleep(200);
        assertThat(ledgerCount(owner, "LIVE_SCENE")).isOne();
        AiUsageLedgerRecord row = ledgerRows(owner, "LIVE_SCENE").getFirst();
        assertThat(row.getStatus()).isEqualTo("CANCELLED");
        assertThat(row.getAudioSeconds()).isEqualByComparingTo(new BigDecimal("0.02"));
        assertThat(GEMINI.liveFrames("realtimeInput")).hasSize(1);
        assertThat(get(owner, base + "/prep-sessions/" + sessionId, 200)
            .required("status").asString()).isEqualTo("ACTIVE");
    }

    @Test
    void oversizedBinaryFrameClosesWith1003() throws Exception {
        Session owner = devLogin("voice_audio_oversize_owner");
        UUID campaign = createCampaign(owner, "Ashvale");
        UUID character = createCharacter(owner, campaign);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");
            client.sendBinary(new byte[4098]);
            assertThat(client.awaitClosed(TIMEOUT)).isEqualTo(1003);
        }

        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        assertThat(GEMINI.liveFrames("realtimeInput")).isEmpty();
        assertThat(ledgerRows(owner, "LIVE_SCENE").getFirst().getAudioSeconds())
            .isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void unknownControlEventsAreIgnoredAndSessionContinues() throws Exception {
        Session owner = devLogin("voice_audio_unknown_owner");
        UUID campaign = createCampaign(owner, "Emberfall");
        UUID character = createCharacter(owner, campaign);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            client.sendText("not-json");
            client.sendText("{\"type\":\"mystery_event\"}");
            client.sendText("{\"type\":123}");
            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, TIMEOUT);
            assertThat(client.pollEvent(Duration.ofMillis(200))).isNull();
            client.sendClose();
        }

        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        assertThat(ledgerRows(owner, "LIVE_SCENE").getFirst().getStatus()).isEqualTo("CANCELLED");
    }

    @Test
    void transcriptAggregationSkipsBlankTurnsAndEnforcesTurnAndLengthLimits() throws Exception {
        Session owner = devLogin("voice_audio_limits_owner");
        UUID campaign = createCampaign(owner, "Highreach");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        List<String> messages = new ArrayList<>();
        messages.add(GeminiStubServer.liveInputTranscription("x".repeat(4500), true));
        messages.add(GeminiStubServer.liveInputTranscription("   ", true));
        messages.add(GeminiStubServer.liveInputTranscription("", true));
        for (int i = 1; i <= 204; i++) {
            messages.add(GeminiStubServer.liveInputTranscription("р" + i, true));
        }

        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            assertThat(client.nextStatus()).isEqualTo("live");

            GEMINI.enqueueLiveMessages("realtimeInput", messages.toArray(String[]::new));
            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, TIMEOUT);

            int deltas = 0;
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (deltas < 205) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new AssertionError("Timed out waiting for transcript deltas; got " + deltas);
                }
                VoiceWsTestClient.Inbound event = client.nextEvent(Duration.ofNanos(remaining));
                if (event.isBinary()) {
                    continue;
                }
                JsonNode node = JSON.readTree(event.text());
                JsonNode type = node.get("type");
                if (type != null && "transcript_delta".equals(type.asString())) {
                    deltas++;
                }
            }
            client.sendClose();
        }

        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        JsonNode stored = get(owner, base + "/prep-sessions/" + sessionId, 200);
        JsonNode turns = stored.required("transcript").required("turns");
        assertThat(turns).hasSize(200);
        assertThat(turns.get(0).required("role").asString()).isEqualTo("PLAYER");
        assertThat(turns.get(0).required("content").asString())
            .hasSize(4000)
            .isEqualTo("x".repeat(4000));
        assertThat(turns.get(1).required("content").asString()).isEqualTo("р1");
        assertThat(turns.get(199).required("content").asString()).isEqualTo("р199");
    }

    private static void assertDelta(JsonNode node, String role, String text, boolean isFinal) {
        assertThat(node.required("type").asString()).isEqualTo("transcript_delta");
        assertThat(node.required("role").asString()).isEqualTo(role);
        assertThat(node.required("text").asString()).isEqualTo(text);
        assertThat(node.required("final").asBoolean()).isEqualTo(isFinal);
    }

    private static JsonNode nextEventOfType(VoiceWsTestClient client, String type, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new AssertionError("Timed out waiting for event type " + type);
            }
            VoiceWsTestClient.Inbound event = client.nextEvent(Duration.ofNanos(remaining));
            if (event.isBinary()) {
                continue;
            }
            JsonNode node = JSON.readTree(event.text());
            JsonNode eventType = node.get("type");
            if (eventType != null && type.equals(eventType.asString())) {
                return node;
            }
        }
    }
}
