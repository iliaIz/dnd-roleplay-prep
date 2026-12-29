package com.dndprep;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            Reply current = reply;
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
            journal.add(new Request(exchange.getRequestMethod(), path, body));
            // Record the attempt before waiting, even if the caller times out.
            Thread.sleep(current.delay());
            TextResponse text = path.endsWith(":generateContent") ? nextText(current.text()) : null;
            byte[] response = JSON.writeValueAsBytes(current.body(path, text));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(current.status(), response.length);
            exchange.getResponseBody().write(response);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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
        server.stop(0);
        executor.shutdownNow();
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
