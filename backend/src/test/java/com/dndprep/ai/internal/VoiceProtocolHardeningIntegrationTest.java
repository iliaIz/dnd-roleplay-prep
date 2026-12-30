package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.GeminiStubServer.LiveFrame;
import com.dndprep.VoiceWsTestClient;
import com.dndprep.VoiceWsTestClient.Inbound;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class VoiceProtocolHardeningIntegrationTest extends AbstractVoiceIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Test
    void acceptsBinaryUpstreamFramesForSetupCompleteAndDownstreamAudioWhileIgnoringInvalidBinaryJson()
        throws Exception {
        Session owner = devLogin("voice_protocol_hardening_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        UUID sessionId = UUID.fromString(createVoiceScene(owner, campaign, character).required("id").asString());

        byte[] downstreamPcm = new byte[1920];
        for (int i = 0; i < downstreamPcm.length; i++) {
            downstreamPcm[i] = (byte) (i % 127);
        }

        GEMINI.liveSetAutoSetupComplete(false);
        try (VoiceWsTestClient client = connectVoice(owner, sessionId)) {
            assertThat(client.nextStatus()).isEqualTo("connecting");
            LiveFrame setup = GEMINI.awaitLiveFrame("setup", TIMEOUT);
            assertThat(setup.json().at("/setup/tools/0/functionDeclarations/0/behavior").asString())
                .isEqualTo("NON_BLOCKING");

            assertThat(GEMINI.sendLiveBinary(GeminiStubServer.liveSetupComplete())).isTrue();
            assertThat(client.nextStatus()).isEqualTo("live");

            assertThat(GEMINI.sendLiveBinary(GeminiStubServer.liveAudioServerContent(downstreamPcm))).isTrue();
            assertThat(GEMINI.sendLiveBinary("not-json")).isTrue();
            GEMINI.enqueueLiveMessages("realtimeInput",
                GeminiStubServer.liveInputTranscription("Бинарный ", false),
                GeminiStubServer.liveInputTranscription("поток.", true));

            client.sendBinary(new byte[640]);
            GEMINI.awaitLiveFrameCount("realtimeInput", 1, TIMEOUT);

            List<byte[]> audioFrames = new ArrayList<>();
            List<JsonNode> deltas = new ArrayList<>();
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (audioFrames.size() < 2 || deltas.size() < 2) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new AssertionError("Timed out waiting for binary audio and text transcript events; frames="
                        + audioFrames.size() + " deltas=" + deltas.size());
                }
                Inbound event = client.nextEvent(Duration.ofNanos(remaining));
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
            assertThat(audioFrames.get(0)).containsExactly(Arrays.copyOfRange(downstreamPcm, 0, 960));
            assertThat(audioFrames.get(1)).containsExactly(Arrays.copyOfRange(downstreamPcm, 960, 1920));

            assertThat(deltas.get(0).required("role").asString()).isEqualTo("PLAYER");
            assertThat(deltas.get(0).required("text").asString()).isEqualTo("Бинарный ");
            assertThat(deltas.get(0).required("final").asBoolean()).isFalse();
            assertThat(deltas.get(1).required("role").asString()).isEqualTo("PLAYER");
            assertThat(deltas.get(1).required("text").asString()).isEqualTo("поток.");
            assertThat(deltas.get(1).required("final").asBoolean()).isTrue();

            client.sendClose();
        }

        await("cancelled ledger row", () -> ledgerCount(owner, "LIVE_SCENE") == 1);
        assertThat(ledgerRows(owner, "LIVE_SCENE").getFirst().getStatus()).isEqualTo("CANCELLED");
    }
}
