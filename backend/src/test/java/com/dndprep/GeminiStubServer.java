package com.dndprep;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Loopback endpoint for HttpOptions.baseUrl for embeddings and structured text generation. */
public final class GeminiStubServer implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final Pattern MODEL = Pattern.compile("/models/([^/:]+):");
    private static final Map<String, float[]> EMBEDDING = unitEmbedding();
    private static final String DEFAULT_TEXT = "{\"reply\":\"Первый вопрос?\",\"complete\":false,\"anchors\":[]}";
    private static final int DEFAULT_PROMPT_TOKENS = 100;
    private static final int DEFAULT_CANDIDATE_TOKENS = 20;

    private final HttpServer server;
    private final GeminiLiveStubServer live;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final List<Request> journal = new CopyOnWriteArrayList<>();
    private final Queue<TextResponse> textQueue = new ConcurrentLinkedQueue<>();
    private volatile Reply reply = new Reply(200, Duration.ZERO, new TextResponse(DEFAULT_TEXT, DEFAULT_PROMPT_TOKENS, DEFAULT_CANDIDATE_TOKENS));

    public GeminiStubServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
        live = new GeminiLiveStubServer(this);
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void respondWithSuccess() {
        Reply current = reply;
        reply = new Reply(200, Duration.ZERO, current.text());
    }

    public void respondAfter(Duration delay) {
        Reply current = reply;
        reply = new Reply(200, delay, current.text());
    }

    public void respondWithError(int status) {
        if (status != 429 && status != 500) {
            throw new IllegalArgumentException("Expected 429 or 500");
        }
        textQueue.clear();
        reply = new Reply(status, Duration.ZERO, reply.text());
    }

    /** Replaces the default generateContent reply and clears queued replies. */
    public void respondWithText(String text) {
        respondWithText(text, DEFAULT_PROMPT_TOKENS, DEFAULT_CANDIDATE_TOKENS);
    }

    public void respondWithText(String text, int promptTokens, int candidatesTokens) {
        textQueue.clear();
        reply = new Reply(200, Duration.ZERO, new TextResponse(text, promptTokens, candidatesTokens));
    }

    /** Queues one generateContent reply; the queue is consumed before the default reply. */
    public void enqueueText(String text) {
        enqueueText(text, DEFAULT_PROMPT_TOKENS, DEFAULT_CANDIDATE_TOKENS);
    }

    public void enqueueText(String text, int promptTokens, int candidatesTokens) {
        textQueue.add(new TextResponse(text, promptTokens, candidatesTokens));
    }

    public int requestCount() {
        return journal.size();
    }

    public List<Request> requests() {
        return List.copyOf(journal);
    }

    public void reset() {
        textQueue.clear();
        reply = new Reply(200, Duration.ZERO, new TextResponse(DEFAULT_TEXT, DEFAULT_PROMPT_TOKENS, DEFAULT_CANDIDATE_TOKENS));
        journal.clear();
        live.reset();
    }

    // --- Gemini Live loopback WebSocket mode ------------------------------------------------

    /** Base URL ({@code ws://127.0.0.1:<port>}) of the loopback RFC 6455 Gemini Live stub. */
    public String liveBaseUrl() {
        return live.baseUrl();
    }

    /** Full Gemini Live WebSocket URL ({@code ws://127.0.0.1:<port>/ws/...BidiGenerateContent}). */
    public String liveUrl() {
        return live.url();
    }

    /** HTTP-scheme view of the live stub base URL for wiring {@code app.gemini.base-url} (http → ws in transport). */
    public String liveHttpBaseUrl() {
        return live.httpBaseUrl();
    }

    /** API key accepted on {@code x-goog-api-key}; defaults to {@link GeminiLiveStubServer#DEFAULT_API_KEY}. */
    public void liveExpectApiKey(String apiKey) {
        live.expectApiKey(apiKey);
    }

    /** When enabled (default), every inbound {@code setup} frame is acknowledged with {@code setupComplete}. */
    public void liveSetAutoSetupComplete(boolean enabled) {
        live.setAutoSetupComplete(enabled);
    }

    /** Rejects the next {@code count} WebSocket upgrades with the given HTTP status (handshake error injection). */
    public void liveFailNextHandshakes(int count, int httpStatus) {
        live.failNextHandshakes(count, httpStatus);
    }

    /** Once {@code acceptedConnections} upgrades succeeded, rejects every later upgrade (fail after N reconnects). */
    public void liveFailHandshakesAfter(int acceptedConnections, int httpStatus) {
        live.failHandshakesAfter(acceptedConnections, httpStatus);
    }

    /** Loads a reusable scenario fixture from {@code classpath:/ai/transcripts/<name>.json}. */
    public void enqueueLiveScenario(String fixtureName) {
        live.enqueueScenario(GeminiLiveStubServer.loadFixture(fixtureName));
    }

    /** Registers steps from an inline scenario JSON ({@code {"steps":[{"trigger":...,"send":[...]}]}}). */
    public void enqueueLiveScenario(JsonNode scenario) {
        live.enqueueScenario(scenario);
    }

    /**
     * Queues JSON messages sent when an inbound frame of the given trigger type is received
     * ({@code connect}, {@code setup}, {@code realtimeInput}, {@code clientContent}, {@code toolResponse},
     * {@code contextUpdate} or {@code *}). Each matching inbound frame consumes the next queued step for
     * that trigger type, in order.
     */
    public void enqueueLiveMessages(String trigger, String... jsonMessages) {
        live.enqueueMessages(trigger, jsonMessages);
    }

    /** Queues JSON messages (as Jackson nodes) triggered by an inbound frame type. */
    public void enqueueLiveMessages(String trigger, JsonNode... messages) {
        live.enqueueMessages(trigger, Arrays.stream(messages).map(GeminiStubServer::writeJson).toList());
    }

    /** Drops the triggering connection abruptly (TCP drop without a close frame). */
    public void enqueueLiveDrop(String trigger) {
        live.enqueueDrop(trigger);
    }

    /** Closes the triggering connection with a WebSocket close frame. */
    public void enqueueLiveClose(String trigger, int closeCode, String reason) {
        live.enqueueClose(trigger, closeCode, reason);
    }

    /** Sends a JSON message to the most recently opened connection (e.g. mid-stream {@code goAway}). */
    public boolean sendLiveMessage(String jsonMessage) {
        return live.sendToLatest(jsonMessage);
    }

    /** Sends a JSON message as a binary WebSocket frame to the most recently opened connection. */
    public boolean sendLiveBinary(String jsonMessage) {
        return live.sendBinaryToLatest(jsonMessage);
    }

    /** Sends a binary message split into WebSocket fragments to the most recently opened connection. */
    public boolean sendLiveBinaryFragments(String... parts) {
        return live.sendBinaryFragmentsToLatest(parts);
    }

    /** Sends a text message split into WebSocket fragments to the most recently opened connection. */
    public boolean sendLiveTextFragments(String... parts) {
        return live.sendTextFragmentsToLatest(parts);
    }

    /** Sends a JSON message to every open live connection. */
    public int broadcastLiveMessage(String jsonMessage) {
        return live.broadcast(jsonMessage);
    }

    /** Abruptly drops every open live connection (TCP RST, no close frame). */
    public void dropLiveConnections() {
        live.dropAll();
    }

    /** Closes every open live connection with a WebSocket close frame. */
    public void closeLiveConnections(int closeCode, String reason) {
        live.closeAll(closeCode, reason);
    }

    public List<LiveFrame> liveFrames() {
        return live.frames();
    }

    public List<LiveFrame> liveFrames(String type) {
        return live.frames(type);
    }

    /** Waits for a journaled inbound frame matching the predicate; throws {@link AssertionError} on timeout. */
    public LiveFrame awaitLiveEvent(Predicate<LiveFrame> predicate, Duration timeout) {
        return live.awaitEvent(predicate, timeout);
    }

    /** Waits for the first journaled inbound frame of the given type; throws {@link AssertionError} on timeout. */
    public LiveFrame awaitLiveFrame(String type, Duration timeout) {
        return live.awaitEvent(frame -> frame.type().equals(type), timeout);
    }

    /** Waits until at least {@code expected} inbound frames of the given type are journaled; throws {@link AssertionError} on timeout. */
    public void awaitLiveFrameCount(String type, int expected, Duration timeout) {
        live.awaitFrameCount(type, expected, timeout);
    }

    /** Waits until at least {@code expected} WebSocket upgrades were accepted; throws {@link AssertionError} on timeout. */
    public void awaitLiveConnectionCount(int expected, Duration timeout) {
        live.awaitConnectionCount(expected, timeout);
    }

    public int liveConnectionCount() {
        return live.connections().size();
    }

    public int liveOpenConnectionCount() {
        return live.openConnectionCount();
    }

    public List<LiveConnection> liveConnections() {
        return live.connections();
    }

    /** Every WebSocket upgrade attempt, accepted ({@code httpStatus=101}) or rejected. */
    public List<LiveHandshake> liveHandshakeAttempts() {
        return live.handshakeAttempts();
    }

    // --- Gemini Live server message builders ------------------------------------------------

    public static String liveSetupComplete() {
        return "{\"setupComplete\":{}}";
    }

    /** {@code serverContent.modelTurn} carrying a 24 kHz PCM16 inline audio payload. */
    public static String liveAudioServerContent(byte[] pcm16At24kHz) {
        Map<String, Object> inlineData = new LinkedHashMap<>();
        inlineData.put("mimeType", "audio/pcm;rate=24000");
        inlineData.put("data", Base64.getEncoder().encodeToString(pcm16At24kHz));
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("inlineData", inlineData);
        Map<String, Object> turn = new LinkedHashMap<>();
        turn.put("parts", List.of(part));
        Map<String, Object> serverContent = new LinkedHashMap<>();
        serverContent.put("modelTurn", turn);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("serverContent", serverContent);
        return writeJson(message);
    }

    /** Deterministic 24 kHz PCM16 audio frame of {@code bytes} length (multiple of 2). */
    public static String liveAudioChunk(int bytes) {
        if (bytes < 0 || bytes % 2 != 0) {
            throw new IllegalArgumentException("PCM16 frame length must be a non-negative even number");
        }
        byte[] pcm = new byte[bytes];
        for (int i = 0; i < bytes; i += 2) {
            int sample = (i / 2) % 2 == 0 ? 1024 : -1024;
            pcm[i] = (byte) (sample & 0xFF);
            pcm[i + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        return liveAudioServerContent(pcm);
    }

    public static String liveInputTranscription(String text, boolean finished) {
        return liveTranscription("inputTranscription", text, finished);
    }

    public static String liveOutputTranscription(String text, boolean finished) {
        return liveTranscription("outputTranscription", text, finished);
    }

    private static String liveTranscription(String field, String text, boolean finished) {
        Map<String, Object> transcription = new LinkedHashMap<>();
        transcription.put("text", text);
        transcription.put("finished", finished);
        Map<String, Object> serverContent = new LinkedHashMap<>();
        serverContent.put(field, transcription);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("serverContent", serverContent);
        return writeJson(message);
    }

    public static String liveTurnComplete() {
        return "{\"serverContent\":{\"turnComplete\":true}}";
    }

    public static String liveInterrupted() {
        return "{\"serverContent\":{\"interrupted\":true}}";
    }

    public static String liveToolCall(String id, String name, Map<String, ?> args) {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("id", id);
        call.put("name", name);
        call.put("args", args);
        Map<String, Object> toolCall = new LinkedHashMap<>();
        toolCall.put("functionCalls", List.of(call));
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("toolCall", toolCall);
        return writeJson(message);
    }

    public static String liveLookupLoreCall(String id, String query) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("query", query);
        return liveToolCall(id, "lookup_lore", args);
    }

    /** {@code toolCall} for {@code lookup_lore} without an {@code id} field. */
    public static String liveLookupLoreCallWithoutId(String query) {
        return liveLookupLoreCallWithRawId(null, query);
    }

    /** {@code toolCall} for {@code lookup_lore} with a blank {@code id} string. */
    public static String liveLookupLoreCallWithBlankId(String query) {
        return liveLookupLoreCallWithRawId("   ", query);
    }

    private static String liveLookupLoreCallWithRawId(String id, String query) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("query", query);
        Map<String, Object> call = new LinkedHashMap<>();
        if (id != null) {
            call.put("id", id);
        }
        call.put("name", "lookup_lore");
        call.put("args", args);
        Map<String, Object> toolCall = new LinkedHashMap<>();
        toolCall.put("functionCalls", List.of(call));
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("toolCall", toolCall);
        return writeJson(message);
    }

    public static String liveToolCallCancellation(String... ids) {
        Map<String, Object> cancellation = new LinkedHashMap<>();
        cancellation.put("ids", List.of(ids));
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("toolCallCancellation", cancellation);
        return writeJson(message);
    }

    /** Includes both {@code newHandle} (Gemini wire name) and {@code handle} alias for consumers. */
    public static String liveSessionResumptionUpdate(String handle, boolean resumable) {
        Map<String, Object> update = new LinkedHashMap<>();
        update.put("newHandle", handle);
        update.put("handle", handle);
        update.put("resumable", resumable);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("sessionResumptionUpdate", update);
        return writeJson(message);
    }

    /** {@code timeLeft} is a protobuf Duration string such as {@code "5s"} or {@code "1.5s"}. */
    public static String liveGoAway(String timeLeft) {
        Map<String, Object> goAway = new LinkedHashMap<>();
        goAway.put("timeLeft", timeLeft);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("goAway", goAway);
        return writeJson(message);
    }

    public static String liveUsageMetadata(int promptTokens, int responseTokens) {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("promptTokenCount", promptTokens);
        usage.put("responseTokenCount", responseTokens);
        usage.put("totalTokenCount", promptTokens + responseTokens);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("usageMetadata", usage);
        return writeJson(message);
    }

    private static String writeJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize Gemini live stub message", e);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
            RestResponse response;
            try {
                response = respondRest(exchange.getRequestMethod(), path, body);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), response.body().length);
            exchange.getResponseBody().write(response.body());
        }
    }

    /** Records and answers one REST call; shared by the HTTP listener and the Live port's REST fallback. */
    RestResponse respondRest(String method, String path, String body) throws IOException, InterruptedException {
        Reply current = reply;
        journal.add(new Request(method, path, body));
        // Record the attempt before waiting, even if the caller times out.
        Thread.sleep(current.delay());
        TextResponse text = path.endsWith(":generateContent") ? nextText(current.text()) : null;
        byte[] response = JSON.writeValueAsBytes(current.body(path, text));
        return new RestResponse(current.status(), response);
    }

    record RestResponse(int status, byte[] body) {
    }

    private TextResponse nextText(TextResponse fallback) {
        TextResponse queued = textQueue.poll();
        return queued != null ? queued : fallback;
    }

    private static Map<String, float[]> unitEmbedding() {
        float[] values = new float[768];
        values[0] = 1.0f;
        return Map.of("values", values);
    }

    @Override
    public void close() {
        live.close();
        server.stop(0);
        executor.shutdownNow();
    }

    /** Journaled inbound Gemini Live WebSocket frame. */
    public record LiveFrame(int connectionId, String type, JsonNode json, String rawText, int audioBytes) {
        public boolean hasAudio() {
            return audioBytes > 0;
        }

        @Override
        public String toString() {
            return "LiveFrame[connection=" + connectionId + ", type=" + type + ", audioBytes=" + audioBytes + "]";
        }
    }

    /** Accepted Gemini Live WebSocket connection with its upgrade request headers (lower-cased names). */
    public record LiveConnection(int id, String path, Map<String, String> headers) {
        public String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }

        public String apiKey() {
            return header("x-goog-api-key");
        }
    }

    /** Every WebSocket upgrade attempt, accepted ({@code httpStatus=101}) or rejected (e.g. 401/403/503). */
    public record LiveHandshake(
        int attempt,
        String method,
        String path,
        Map<String, String> headers,
        boolean accepted,
        int httpStatus
    ) {
        public String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }

        public String apiKey() {
            return header("x-goog-api-key");
        }
    }

    private record TextResponse(String text, int promptTokens, int candidatesTokens) {
    }

    private record Reply(int status, Duration delay, TextResponse text) {
        Map<String, ?> body(String path, TextResponse generated) {
            if (status != 200) {
                String reason = status == 429 ? "RESOURCE_EXHAUSTED" : "INTERNAL";
                return Map.of("error", Map.of("code", status, "status", reason, "message", "Stub error"));
            }
            if (path.endsWith(":generateContent")) {
                return Map.of(
                    "candidates", List.of(Map.of(
                        "content", Map.of("parts", List.of(Map.of("text", generated.text())), "role", "model"),
                        "finishReason", "STOP"
                    )),
                    "usageMetadata", Map.of(
                        "promptTokenCount", generated.promptTokens(),
                        "candidatesTokenCount", generated.candidatesTokens()
                    )
                );
            }
            return path.endsWith(":batchEmbedContents")
                ? Map.of("embeddings", List.of(EMBEDDING))
                : Map.of("embedding", EMBEDDING);
        }
    }

    public record Request(String method, String path, String body) {
        @Override
        public String toString() {
            // Journal assertion failures should not print the text being sent.
            return method + " " + path;
        }

        public String model() {
            var matcher = MODEL.matcher(path);
            if (!matcher.find()) {
                throw new IllegalStateException("Missing model in Gemini request path");
            }
            return matcher.group(1);
        }

        public int outputDimensionality() {
            var root = JSON.readTree(body);
            var request = root.has("requests") ? root.at("/requests/0") : root;
            return request.required("outputDimensionality").intValue();
        }

        public boolean isGenerateContent() {
            return path.endsWith(":generateContent");
        }

        public JsonNode jsonBody() {
            return JSON.readTree(body);
        }

        public String systemInstruction() {
            return textAt(jsonBody().at("/systemInstruction/parts/0/text"));
        }

        public String userMessage() {
            return textAt(jsonBody().at("/contents/0/parts/0/text"));
        }

        public String responseMimeType() {
            return textAt(jsonBody().at("/generationConfig/responseMimeType"));
        }

        public JsonNode responseJsonSchema() {
            return jsonBody().at("/generationConfig/responseJsonSchema");
        }

        private static String textAt(JsonNode node) {
            return node == null || node.isMissingNode() || node.isNull() ? null : node.asString();
        }
    }
}
