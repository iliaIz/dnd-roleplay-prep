package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiLiveStubServer;
import com.dndprep.GeminiStubServer;
import com.dndprep.GeminiStubServer.LiveConnection;
import com.dndprep.GeminiStubServer.LiveFrame;
import com.dndprep.ai.internal.GeminiLiveTransport.LiveConnectRequest;
import com.dndprep.ai.internal.GeminiLiveTransport.LiveListener;
import com.dndprep.ai.internal.GeminiLiveTransport.LiveUpstream;
import com.dndprep.shared.config.AppProperties;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Contract and URI tests for the JDK WebSocket transport against the loopback Gemini Live stub. */
class JdkGeminiLiveTransportTest {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String KEY = "test-gemini-key";
    private static final String SYSTEM = "Ты — мастер живой сцены (live_scene_v1)";

    @AutoClose
    private final GeminiStubServer stub = new GeminiStubServer();

    @Test
    void buildsWebSocketEndpointFromBaseUrlAndApiVersion() {
        assertThat(JdkGeminiLiveTransport.endpointUri("http://127.0.0.1:1234/", "v1beta"))
            .isEqualTo(java.net.URI.create(
                "ws://127.0.0.1:1234/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"));
        assertThat(JdkGeminiLiveTransport.endpointUri("https://example.test", null))
            .isEqualTo(java.net.URI.create(
                "wss://example.test/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"));
        assertThat(JdkGeminiLiveTransport.endpointUri(null, ""))
            .isEqualTo(java.net.URI.create(
                "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta"
                    + ".GenerativeService.BidiGenerateContent"));
        assertThat(JdkGeminiLiveTransport.endpointUri("wss://host", "v1alpha"))
            .isEqualTo(java.net.URI.create(
                "wss://host/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent"));
    }

    @Test
    void connectsWithApiKeySendsSetupAndDeliversSetupComplete() throws Exception {
        RecordingListener listener = new RecordingListener();
        JdkGeminiLiveTransport transport = new JdkGeminiLiveTransport(
            properties(stub.liveHttpBaseUrl(), KEY));
        LiveUpstream upstream = transport.open(
            new LiveConnectRequest("gemini-3.8-live", SYSTEM, null),
            listener
        );
        try {
            stub.awaitLiveConnectionCount(1, TIMEOUT);
            LiveConnection connection = stub.liveConnections().getFirst();
            assertThat(connection.path()).isEqualTo(GeminiLiveStubServer.PATH);
            assertThat(connection.apiKey()).isEqualTo(KEY);
            assertThat(connection.header("x-goog-api-key")).isEqualTo(KEY);
            assertThat(stub.liveHandshakeAttempts()).singleElement().satisfies(attempt -> {
                assertThat(attempt.accepted()).isTrue();
                assertThat(attempt.httpStatus()).isEqualTo(101);
                assertThat(attempt.apiKey()).isEqualTo(KEY);
            });

            LiveFrame frame = stub.awaitLiveFrame("setup", TIMEOUT);
            JsonNode setup = frame.json().at("/setup");
            assertThat(setup.at("/model").asString()).isEqualTo("models/gemini-3.8-live");
            assertThat(setup.at("/generationConfig/responseModalities/0").asString()).isEqualTo("AUDIO");
            assertThat(setup.at("/inputAudioTranscription").isObject()).isTrue();
            assertThat(setup.at("/outputAudioTranscription").isObject()).isTrue();
            assertThat(setup.at("/systemInstruction/parts/0/text").asString()).isEqualTo(SYSTEM);
            assertThat(setup.at("/tools/0/functionDeclarations/0/name").asString()).isEqualTo("lookup_lore");
            assertThat(setup.at("/tools/0/functionDeclarations/0/behavior").asString())
                .isEqualTo("NON_BLOCKING");
            assertThat(setup.at("/sessionResumption").isObject()).isTrue();
            assertThat(setup.at("/sessionResumption/handle").isMissingNode()).isTrue();

            assertThat(listener.opened.await(5, TimeUnit.SECONDS)).isTrue();
            String text = listener.texts.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertThat(text).isNotNull();
            assertThat(JSON.readTree(text).has("setupComplete")).isTrue();
            assertThat(listener.errors).isEmpty();
        } finally {
            upstream.close();
        }
        await("upstream closed", () -> stub.liveOpenConnectionCount() == 0);
    }

    @Test
    void sendsResumptionHandleAndDoesNotDoubleModelPrefix() throws Exception {
        RecordingListener listener = new RecordingListener();
        JdkGeminiLiveTransport transport = new JdkGeminiLiveTransport(
            properties(stub.liveHttpBaseUrl(), KEY));
        LiveUpstream upstream = transport.open(
            new LiveConnectRequest("models/custom-live", "sys", "handle-abc"),
            listener
        );
        try {
            LiveFrame frame = stub.awaitLiveFrame("setup", TIMEOUT);
            JsonNode setup = frame.json().at("/setup");
            assertThat(setup.at("/model").asString()).isEqualTo("models/custom-live");
            assertThat(setup.at("/sessionResumption/handle").asString()).isEqualTo("handle-abc");
            assertThat(listener.texts.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)).isNotNull();
        } finally {
            upstream.close();
        }
        await("upstream closed", () -> stub.liveOpenConnectionCount() == 0);
    }

    @Test
    void decodesBinaryFramesFragmentsAndTextOnTheSameListenerPipeline() throws Exception {
        RecordingListener listener = new RecordingListener();
        JdkGeminiLiveTransport transport = new JdkGeminiLiveTransport(
            properties(stub.liveHttpBaseUrl(), KEY));
        LiveUpstream upstream = transport.open(
            new LiveConnectRequest("gemini-3.8-live", SYSTEM, null),
            listener
        );
        try {
            assertThat(listener.opened.await(5, TimeUnit.SECONDS)).isTrue();
            String setupAck = listener.texts.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertThat(setupAck).isNotNull();
            assertThat(JSON.readTree(setupAck).has("setupComplete")).isTrue();

            String binaryMessage = "{\"serverContent\":{\"turnComplete\":true}}";
            assertThat(stub.sendLiveBinary(binaryMessage)).isTrue();
            assertThat(listener.texts.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS))
                .isEqualTo(binaryMessage);

            assertThat(stub.sendLiveBinaryFragments(
                "{\"serverContent\":{\"input",
                "Transcription\":{\"text\":\"стражник\",\"finished\":true}}}")).isTrue();
            String fragmentedBinary = listener.texts.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertThat(fragmentedBinary).isNotNull();
            assertThat(JSON.readTree(fragmentedBinary).at("/serverContent/inputTranscription/text").asString())
                .isEqualTo("стражник");

            assertThat(stub.sendLiveTextFragments(
                "{\"serverContent\":",
                "{\"outputTranscription\":{\"text\":\"идёт?\",\"finished\":true}}}")).isTrue();
            String fragmentedText = listener.texts.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            assertThat(fragmentedText).isNotNull();
            assertThat(JSON.readTree(fragmentedText).at("/serverContent/outputTranscription/text").asString())
                .isEqualTo("идёт?");

            String trailingBinary = "{\"setupComplete\":{}}";
            assertThat(stub.sendLiveBinary(trailingBinary)).isTrue();
            assertThat(listener.texts.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS))
                .isEqualTo(trailingBinary);
            assertThat(listener.errors).isEmpty();
        } finally {
            upstream.close();
        }
        await("upstream closed", () -> stub.liveOpenConnectionCount() == 0);
    }

    private static AppProperties properties(String baseUrl, String apiKey) {
        return new AppProperties(
            "http://localhost:5173",
            List.of("http://localhost:5173"),
            new AppProperties.AuthProperties(true),
            new AppProperties.OAuth2Properties(null, null),
            new AppProperties.GeminiProperties(apiKey, "v1beta", baseUrl)
        );
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for " + description, ex);
            }
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private static final class RecordingListener implements LiveListener {

        private final CountDownLatch opened = new CountDownLatch(1);
        private final BlockingQueue<String> texts = new LinkedBlockingQueue<>();
        private final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();

        @Override
        public void onOpen() {
            opened.countDown();
        }

        @Override
        public void onText(String text) {
            texts.add(text);
        }

        @Override
        public void onClose(int statusCode, String reason) {
            closed.complete(statusCode);
        }

        @Override
        public void onError(Throwable error) {
            errors.add(error);
        }
    }
}
