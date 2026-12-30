package com.dndprep;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dndprep.GeminiStubServer.LiveConnection;
import com.dndprep.GeminiStubServer.LiveFrame;
import com.dndprep.GeminiStubServer.LiveHandshake;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Contract tests for the loopback RFC 6455 Gemini Live WebSocket mode of {@link GeminiStubServer}. */
class GeminiStubServerLiveTest {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String KEY = GeminiLiveStubServer.DEFAULT_API_KEY;

    @AutoClose
    private final GeminiStubServer stub = new GeminiStubServer();

    @Test
    void servesRestGenerateContentOnTheLivePortSoOneBaseUrlCoversBothTransports() throws Exception {
        stub.respondWithText("{\"reply\":\"ok\"}", 11, 7);
        HttpRequest request = HttpRequest.newBuilder(
                URI.create(stub.liveHttpBaseUrl() + "/v1beta/models/gemini-2.5-flash:generateContent"))
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", KEY)
            .POST(HttpRequest.BodyPublishers.ofString("{\"contents\":[]}"))
            .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(response.body()).at("/candidates/0/content/parts/0/text").asString())
            .isEqualTo("{\"reply\":\"ok\"}");
        assertThat(stub.requestCount()).isOne();
        assertThat(stub.requests().getFirst().path())
            .isEqualTo("/v1beta/models/gemini-2.5-flash:generateContent");
        assertThat(stub.liveHandshakeAttempts()).isEmpty();
    }

    @Test
    void acceptsHandshakeWithApiKeyJournalsSetupAndSendsSetupComplete() throws Exception {
        LiveClient client = connect(stub.liveUrl(), KEY);
        stub.awaitLiveConnectionCount(1, TIMEOUT);

        assertThat(stub.liveConnectionCount()).isOne();
        assertThat(stub.liveOpenConnectionCount()).isOne();
        LiveConnection connection = stub.liveConnections().getFirst();
        assertThat(connection.path()).isEqualTo(GeminiLiveStubServer.PATH);
        assertThat(connection.apiKey()).isEqualTo(KEY);
        assertThat(connection.header("upgrade")).isEqualToIgnoringCase("websocket");
        assertThat(connection.header("sec-websocket-version")).isEqualTo("13");
        assertThat(connection.header("sec-websocket-key")).isNotBlank();

        client.send(setupFrame());
        LiveFrame setup = stub.awaitLiveFrame("setup", TIMEOUT);
        assertThat(setup.connectionId()).isEqualTo(connection.id());
        assertThat(setup.json().at("/setup/model").asString()).isEqualTo("models/gemini-3.8-live");
        assertThat(setup.json().at("/setup/generationConfig/responseModalities/0").asString()).isEqualTo("AUDIO");
        assertThat(setup.json().at("/setup/tools/0/functionDeclarations/0/name").asString()).isEqualTo("lookup_lore");
        assertThat(setup.json().at("/setup/systemInstruction/parts/0/text").asString()).contains("режиссёр");

        JsonNode ack = client.next();
        assertThat(ack.has("setupComplete")).isTrue();
        assertThat(stub.liveHandshakeAttempts()).singleElement().satisfies(attempt -> {
            assertThat(attempt.accepted()).isTrue();
            assertThat(attempt.httpStatus()).isEqualTo(101);
            assertThat(attempt.apiKey()).isEqualTo(KEY);
        });
    }

    @Test
    void rejectsMissingOrWrongApiKeyWrongPathAndReportsHandshakeAttempts() throws Exception {
        assertThatThrownBy(() -> connect(stub.liveUrl(), "wrong-key")).isInstanceOf(ExecutionException.class);
        LiveHandshake wrong = stub.liveHandshakeAttempts().getLast();
        assertThat(wrong.accepted()).isFalse();
        assertThat(wrong.httpStatus()).isEqualTo(403);
        assertThat(wrong.apiKey()).isEqualTo("wrong-key");

        assertThatThrownBy(() -> connect(stub.liveUrl(), null)).isInstanceOf(ExecutionException.class);
        LiveHandshake missing = stub.liveHandshakeAttempts().getLast();
        assertThat(missing.accepted()).isFalse();
        assertThat(missing.httpStatus()).isEqualTo(401);
        assertThat(missing.apiKey()).isNull();

        assertThatThrownBy(() -> connect(stub.liveBaseUrl() + "/ws/wrong-path", KEY))
            .isInstanceOf(ExecutionException.class);
        LiveHandshake wrongPath = stub.liveHandshakeAttempts().getLast();
        assertThat(wrongPath.accepted()).isFalse();
        assertThat(wrongPath.httpStatus()).isEqualTo(404);
        assertThat(wrongPath.path()).isEqualTo("/ws/wrong-path");
        assertThat(stub.liveConnectionCount()).isZero();

        stub.liveExpectApiKey("custom-live-key");
        connect(stub.liveUrl(), "custom-live-key");
        stub.awaitLiveConnectionCount(1, TIMEOUT);
        assertThat(stub.liveConnections().getFirst().apiKey()).isEqualTo("custom-live-key");
    }

    @Test
    void streamsAudioTranscriptionsTurnCompleteInterruptedAndUsage() throws Exception {
        LiveClient client = connectAndSetup();
        byte[] pcm16k = new byte[640];
        Arrays.fill(pcm16k, (byte) 0x11);

        stub.enqueueLiveMessages(
            "realtimeInput",
            GeminiStubServer.liveInputTranscription("Добрый вечер, ", false),
            GeminiStubServer.liveInputTranscription("стражник.", true),
            GeminiStubServer.liveOutputTranscription("Кто ", false),
            GeminiStubServer.liveAudioChunk(960),
            GeminiStubServer.liveOutputTranscription("идёт?", true),
            GeminiStubServer.liveAudioChunk(960),
            GeminiStubServer.liveInterrupted(),
            GeminiStubServer.liveTurnComplete(),
            GeminiStubServer.liveUsageMetadata(120, 40)
        );
        client.send(realtimeInput(pcm16k));

        LiveFrame frame = stub.awaitLiveFrame("realtimeInput", TIMEOUT);
        assertThat(frame.audioBytes()).isEqualTo(640);
        assertThat(frame.json().at("/realtimeInput/audio/mimeType").asString()).isEqualTo("audio/pcm;rate=16000");

        JsonNode first = client.next();
        assertThat(first.at("/serverContent/inputTranscription/text").asString()).isEqualTo("Добрый вечер, ");
        assertThat(first.at("/serverContent/inputTranscription/finished").asBoolean()).isFalse();
        JsonNode second = client.next();
        assertThat(second.at("/serverContent/inputTranscription/text").asString()).isEqualTo("стражник.");
        assertThat(second.at("/serverContent/inputTranscription/finished").asBoolean()).isTrue();
        JsonNode third = client.next();
        assertThat(third.at("/serverContent/outputTranscription/text").asString()).isEqualTo("Кто ");
        JsonNode audio = client.next();
        assertThat(audio.at("/serverContent/modelTurn/parts/0/inlineData/mimeType").asString())
            .isEqualTo("audio/pcm;rate=24000");
        assertThat(Base64.getDecoder().decode(
            audio.at("/serverContent/modelTurn/parts/0/inlineData/data").asString())).hasSize(960);
        assertThat(client.next().at("/serverContent/outputTranscription/text").asString()).isEqualTo("идёт?");
        assertThat(Base64.getDecoder().decode(
            client.next().at("/serverContent/modelTurn/parts/0/inlineData/data").asString())).hasSize(960);
        assertThat(client.next().at("/serverContent/interrupted").asBoolean()).isTrue();
        assertThat(client.next().at("/serverContent/turnComplete").asBoolean()).isTrue();
        JsonNode usage = client.next();
        assertThat(usage.at("/usageMetadata/promptTokenCount").intValue()).isEqualTo(120);
        assertThat(usage.at("/usageMetadata/responseTokenCount").intValue()).isEqualTo(40);
    }

    @Test
    void deliversToolCallAndToolCallCancellationAndJournalsToolResponse() throws Exception {
        LiveClient client = connectAndSetup();
        stub.enqueueLiveMessages(
            "realtimeInput",
            GeminiStubServer.liveLookupLoreCall("call-1", "архивная стража"),
            GeminiStubServer.liveToolCallCancellation("call-2")
        );
        stub.enqueueLiveMessages(
            "toolResponse",
            GeminiStubServer.liveOutputTranscription("Архивная стража помнит клятву.", true),
            GeminiStubServer.liveTurnComplete()
        );
        client.send(realtimeInput(new byte[640]));

        JsonNode call = client.next();
        assertThat(call.at("/toolCall/functionCalls/0/id").asString()).isEqualTo("call-1");
        assertThat(call.at("/toolCall/functionCalls/0/name").asString()).isEqualTo("lookup_lore");
        assertThat(call.at("/toolCall/functionCalls/0/args/query").asString()).isEqualTo("архивная стража");
        JsonNode cancellation = client.next();
        assertThat(cancellation.at("/toolCallCancellation/ids/0").asString()).isEqualTo("call-2");

        client.send("""
            {"toolResponse":{"functionResponses":[{"id":"call-1","name":"lookup_lore","response":{"output":"Архивная стража помнит клятву."}}]}}
            """);
        LiveFrame toolResponse = stub.awaitLiveFrame("toolResponse", TIMEOUT);
        assertThat(toolResponse.json().at("/toolResponse/functionResponses/0/id").asString()).isEqualTo("call-1");
        assertThat(toolResponse.json().at("/toolResponse/functionResponses/0/name").asString()).isEqualTo("lookup_lore");

        assertThat(client.next().at("/serverContent/outputTranscription/text").asString())
            .isEqualTo("Архивная стража помнит клятву.");
        assertThat(client.next().at("/serverContent/turnComplete").asBoolean()).isTrue();
    }

    @Test
    void emitsSessionResumptionGoAwayAndUsageMetadata() throws Exception {
        LiveClient client = connectAndSetup();
        stub.enqueueLiveMessages(
            "realtimeInput",
            GeminiStubServer.liveSessionResumptionUpdate("handle-42", true),
            GeminiStubServer.liveGoAway("7s"),
            GeminiStubServer.liveUsageMetadata(321, 123)
        );
        client.send(realtimeInput(new byte[640]));

        JsonNode resumption = client.next();
        assertThat(resumption.at("/sessionResumptionUpdate/newHandle").asString()).isEqualTo("handle-42");
        assertThat(resumption.at("/sessionResumptionUpdate/handle").asString()).isEqualTo("handle-42");
        assertThat(resumption.at("/sessionResumptionUpdate/resumable").asBoolean()).isTrue();
        JsonNode goAway = client.next();
        assertThat(goAway.at("/goAway/timeLeft").asString()).isEqualTo("7s");
        JsonNode usage = client.next();
        assertThat(usage.at("/usageMetadata/promptTokenCount").intValue()).isEqualTo(321);
        assertThat(usage.at("/usageMetadata/responseTokenCount").intValue()).isEqualTo(123);

        assertThat(stub.sendLiveMessage(GeminiStubServer.liveTurnComplete())).isTrue();
        assertThat(client.next().at("/serverContent/turnComplete").asBoolean()).isTrue();
        assertThat(stub.broadcastLiveMessage(GeminiStubServer.liveTurnComplete())).isOne();
        assertThat(client.next().at("/serverContent/turnComplete").asBoolean()).isTrue();
    }

    @Test
    void injectsCloseFrameTcpDropAndHandshakeFailures() throws Exception {
        LiveClient closing = connectAndSetup();
        stub.enqueueLiveClose("realtimeInput", 1011, "upstream error");
        closing.send(realtimeInput(new byte[640]));
        assertThat(closing.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1011);
        assertThat(closing.closeReason).isEqualTo("upstream error");
        stub.awaitLiveFrame("realtimeInput", TIMEOUT);

        stub.reset();
        LiveClient dropped = connectAndSetup();
        stub.enqueueLiveDrop("realtimeInput");
        dropped.send(realtimeInput(new byte[640]));
        assertThat(dropped.terminated.get(5, TimeUnit.SECONDS)).isNotNull();
        assertThat(dropped.error).isNotNull();
        stub.awaitLiveFrame("realtimeInput", TIMEOUT);
        awaitOpenConnections(0);

        stub.reset();
        stub.liveFailNextHandshakes(2, 503);
        assertThatThrownBy(() -> connect(stub.liveUrl(), KEY)).isInstanceOf(ExecutionException.class);
        assertThatThrownBy(() -> connect(stub.liveUrl(), KEY)).isInstanceOf(ExecutionException.class);
        connect(stub.liveUrl(), KEY);
        stub.awaitLiveConnectionCount(1, TIMEOUT);
        assertThat(stub.liveHandshakeAttempts())
            .extracting(LiveHandshake::httpStatus)
            .containsExactly(503, 503, 101);

        stub.reset();
        stub.liveFailHandshakesAfter(1, 503);
        LiveClient first = connect(stub.liveUrl(), KEY);
        stub.awaitLiveConnectionCount(1, TIMEOUT);
        assertThatThrownBy(() -> connect(stub.liveUrl(), KEY)).isInstanceOf(ExecutionException.class);
        assertThatThrownBy(() -> connect(stub.liveUrl(), KEY)).isInstanceOf(ExecutionException.class);
        assertThat(stub.liveConnectionCount()).isOne();
        assertThat(stub.liveHandshakeAttempts().stream().filter(attempt -> !attempt.accepted()).toList())
            .hasSize(2)
            .allSatisfy(attempt -> assertThat(attempt.httpStatus()).isEqualTo(503));
        stub.closeLiveConnections(1011, "retry budget exhausted");
        assertThat(first.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1011);
    }

    @Test
    void replaysRegressionFixturesAndHandlesFragmentedAndBinaryFrames() throws Exception {
        List<String> fixtures = List.of(
            "live_setup",
            "live_dialogue_interruption",
            "live_lookup_lore_cancel",
            "live_goaway_resumption",
            "live_coach_pause",
            "live_empty_transcript"
        );
        for (String fixture : fixtures) {
            JsonNode scenario = GeminiLiveStubServer.loadFixture(fixture);
            assertThat(scenario.at("/name").asString()).isNotBlank();
            assertThat(scenario.at("/steps").isArray()).isTrue();
            assertThat(scenario.at("/expectedTranscript").isArray()).isTrue();
        }

        JsonNode dialogue = GeminiLiveStubServer.loadFixture("live_dialogue_interruption");
        assertThat(dialogue.at("/expectedTranscript").size()).isEqualTo(5);
        assertThat(dialogue.at("/steps/1/send").toString()).contains("\"interrupted\":true");

        for (String fixture : fixtures) {
            replayFixture(fixture);
        }

        stub.reset();
        LiveClient fragmented = connect(stub.liveUrl(), KEY);
        String hugeInstruction = "x".repeat(70_000);
        String prefix = "{\"setup\":{\"model\":\"models/gemini-3.8-live\",\"systemInstruction\":{\"parts\":[{\"text\":\"";
        String suffix = "\"}]}}}";
        fragmented.socket.sendText(prefix + hugeInstruction, false).join();
        fragmented.socket.sendText(suffix, true).join();
        LiveFrame setup = stub.awaitLiveFrame("setup", TIMEOUT);
        assertThat(setup.json().at("/setup/systemInstruction/parts/0/text").asString()).isEqualTo(hugeInstruction);
        assertThat(fragmented.next().has("setupComplete")).isTrue();

        fragmented.socket.sendBinary(ByteBuffer.wrap(new byte[]{1, 2, 3, 4}), true).join();
        LiveFrame binary = stub.awaitLiveFrame("binary", TIMEOUT);
        assertThat(binary.audioBytes()).isEqualTo(4);

        stub.reset();
        assertThat(stub.liveFrames()).isEmpty();
        assertThat(stub.liveConnectionCount()).isZero();
        assertThat(stub.liveHandshakeAttempts()).isEmpty();
    }

    private void replayFixture(String fixtureName) throws Exception {
        stub.reset();
        JsonNode scenario = GeminiLiveStubServer.loadFixture(fixtureName);
        stub.enqueueLiveScenario(fixtureName);
        LiveClient client = connect(stub.liveUrl(), KEY);
        client.send(setupFrame());
        stub.awaitLiveFrame("setup", TIMEOUT);
        assertThat(client.next().has("setupComplete")).isTrue();

        int setupConnections = 1;
        int setupStepsReplayed = 0;
        int setupFramesSeen = 1;
        for (JsonNode step : scenario.at("/steps")) {
            String trigger = step.at("/trigger").asString();
            if ("setup".equals(trigger)) {
                if (setupStepsReplayed > 0) {
                    setupConnections++;
                    client = connect(stub.liveUrl(), KEY);
                    stub.awaitLiveConnectionCount(setupConnections, TIMEOUT);
                    client.send(setupFrame());
                    setupFramesSeen++;
                    stub.awaitLiveFrameCount("setup", setupFramesSeen, TIMEOUT);
                    assertThat(client.next().has("setupComplete")).isTrue();
                }
                setupStepsReplayed++;
            } else {
                int nextFrameCount = stub.liveFrames(trigger).size() + 1;
                client.send(triggerFrame(trigger));
                stub.awaitLiveFrameCount(trigger, nextFrameCount, TIMEOUT);
                assertThat(stub.liveFrames(trigger).getLast().connectionId())
                    .isEqualTo(stub.liveConnections().getLast().id());
            }
            for (JsonNode expected : step.at("/send")) {
                assertThat(client.next()).as(fixtureName + " / " + trigger).isEqualTo(expected);
            }
        }
        assertThat(stub.liveConnectionCount()).isEqualTo(setupConnections);
        stub.dropLiveConnections();
    }

    private static String triggerFrame(String trigger) {
        return switch (trigger) {
            case "realtimeInput" -> realtimeInput(new byte[640]);
            case "contextUpdate" -> """
                {"contextUpdate":{"systemInstruction":{"parts":[{"text":"Инструкция режима"}]}}}
                """;
            case "toolResponse" -> """
                {"toolResponse":{"functionResponses":[{"id":"call-1","name":"lookup_lore","response":{"output":"ok"}}]}}
                """;
            case "clientContent" -> """
                {"clientContent":{"turns":[{"role":"user","parts":[{"text":"Привет"}]}],"turnComplete":true}}
                """;
            default -> throw new IllegalArgumentException("Unsupported fixture trigger: " + trigger);
        };
    }

    private LiveClient connectAndSetup() throws Exception {
        LiveClient client = connect(stub.liveUrl(), KEY);
        client.send(setupFrame());
        stub.awaitLiveFrame("setup", TIMEOUT);
        JsonNode ack = client.next();
        assertThat(ack.has("setupComplete")).isTrue();
        return client;
    }

    private LiveClient connect(String url, String apiKey) throws Exception {
        LiveClient client = new LiveClient();
        WebSocket.Builder builder = HTTP.newWebSocketBuilder().connectTimeout(TIMEOUT);
        if (apiKey != null) {
            builder.header("x-goog-api-key", apiKey);
        }
        client.socket = builder.buildAsync(URI.create(url), client).get(5, TimeUnit.SECONDS);
        return client;
    }

    private static String setupFrame() {
        return """
            {
              "setup": {
                "model": "models/gemini-3.8-live",
                "generationConfig": {"responseModalities": ["AUDIO"]},
                "inputAudioTranscription": {},
                "outputAudioTranscription": {},
                "systemInstruction": {"parts": [{"text": "Ты режиссёр сцены."}]},
                "tools": [{"functionDeclarations": [{"name": "lookup_lore", "description": "Поиск по лору",
                  "parameters": {"type": "OBJECT", "properties": {"query": {"type": "STRING"}}, "required": ["query"]}}]}],
                "sessionResumption": {}
              }
            }
            """;
    }

    private static String realtimeInput(byte[] pcm16k) {
        String data = Base64.getEncoder().encodeToString(pcm16k);
        return "{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\"" + data + "\"}}}";
    }

    private void awaitOpenConnections(int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (stub.liveOpenConnectionCount() != expected && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(stub.liveOpenConnectionCount()).isEqualTo(expected);
    }

    private static final class LiveClient implements WebSocket.Listener {

        private final BlockingQueue<JsonNode> inbox = new LinkedBlockingQueue<>();
        private final StringBuilder buffer = new StringBuilder();
        private final java.util.concurrent.CompletableFuture<Integer> closed = new java.util.concurrent.CompletableFuture<>();
        private final java.util.concurrent.CompletableFuture<Object> terminated = new java.util.concurrent.CompletableFuture<>();
        private volatile WebSocket socket;
        private volatile Throwable error;
        private volatile String closeReason;
        private final AtomicInteger binaryMessages = new AtomicInteger();

        @Override
        public void onOpen(WebSocket webSocket) {
            this.socket = webSocket;
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                try {
                    inbox.add(JSON.readTree(buffer.toString()));
                } catch (RuntimeException e) {
                    throw new IllegalStateException("Stub sent invalid JSON: " + buffer, e);
                }
                buffer.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            binaryMessages.incrementAndGet();
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closeReason = reason;
            closed.complete(statusCode);
            terminated.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            this.error = error;
            terminated.complete(error);
        }

        private void send(String json) {
            socket.sendText(json, true).join();
        }

        private JsonNode next() throws InterruptedException {
            JsonNode message = inbox.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertThat(message).as("expected a Gemini Live stub message within " + TIMEOUT).isNotNull();
            return message;
        }
    }
}
