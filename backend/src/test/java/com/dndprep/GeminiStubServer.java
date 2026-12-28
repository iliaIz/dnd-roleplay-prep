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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/** Loopback endpoint for HttpOptions.baseUrl. Each call embeds one text, including SDK batch requests. */
public final class GeminiStubServer implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final Pattern MODEL = Pattern.compile("/models/([^/:]+):");
    private static final Map<String, float[]> EMBEDDING = unitEmbedding();

    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final List<Request> journal = new CopyOnWriteArrayList<>();
    private volatile Reply reply = new Reply(200, Duration.ZERO);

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
        respondAfter(Duration.ZERO);
    }

    public void respondAfter(Duration delay) {
        reply = new Reply(200, delay);
    }

    public void respondWithError(int status) {
        if (status != 429 && status != 500) {
            throw new IllegalArgumentException("Expected 429 or 500");
        }
        reply = new Reply(status, Duration.ZERO);
    }

    public int requestCount() {
        return journal.size();
    }

    public List<Request> requests() {
        return List.copyOf(journal);
    }

    public void reset() {
        respondWithSuccess();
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
            byte[] response = JSON.writeValueAsBytes(current.body(path));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(current.status(), response.length);
            exchange.getResponseBody().write(response);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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

    private record Reply(int status, Duration delay) {
        Map<String, ?> body(String path) {
            if (status != 200) {
                String reason = status == 429 ? "RESOURCE_EXHAUSTED" : "INTERNAL";
                return Map.of("error", Map.of("code", status, "status", reason, "message", "Stub error"));
            }
            return path.endsWith(":batchEmbedContents")
                ? Map.of("embeddings", List.of(EMBEDDING))
                : Map.of("embedding", EMBEDDING);
        }
    }

    public record Request(String method, String path, String body) {
        @Override
        public String toString() {
            // Journal assertion failures should not print the text being embedded.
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
    }
}
