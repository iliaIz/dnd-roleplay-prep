package com.dndprep.ai.internal;

import com.dndprep.shared.config.AppProperties;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class JdkGeminiLiveTransport implements GeminiLiveTransport {

    private static final String DEFAULT_API_VERSION = "v1beta";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final JsonMapper JSON = JsonMapper.shared();

    private final HttpClient httpClient;
    private final String apiKey;
    private final URI endpoint;

    JdkGeminiLiveTransport(AppProperties properties) {
        var gemini = properties == null ? null : properties.gemini();
        this.apiKey = gemini == null || gemini.apiKey() == null ? "" : gemini.apiKey().strip();
        this.endpoint = endpointUri(
            gemini == null ? null : gemini.baseUrl(),
            gemini == null ? null : gemini.apiVersion()
        );
        this.httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    }

    @Override
    public LiveUpstream open(LiveConnectRequest request, LiveListener listener) {
        if (apiKey.isBlank()) {
            throw new IllegalStateException("GEMINI_API_KEY is not configured");
        }
        LiveSocket socket = new LiveSocket(request, listener);
        socket.start();
        return socket;
    }

    static URI endpointUri(@Nullable String baseUrl, @Nullable String apiVersion) {
        String base;
        if (baseUrl == null || baseUrl.isBlank()) {
            base = "wss://generativelanguage.googleapis.com";
        } else {
            String trimmed = baseUrl.strip();
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            if (trimmed.startsWith("http://")) {
                base = "ws://" + trimmed.substring("http://".length());
            } else if (trimmed.startsWith("https://")) {
                base = "wss://" + trimmed.substring("https://".length());
            } else if (trimmed.startsWith("ws://") || trimmed.startsWith("wss://")) {
                base = trimmed;
            } else {
                base = "wss://" + trimmed;
            }
        }
        String version = apiVersion == null || apiVersion.isBlank() ? DEFAULT_API_VERSION : apiVersion.strip();
        return URI.create(base
            + "/ws/google.ai.generativelanguage." + version + ".GenerativeService.BidiGenerateContent");
    }

    private static String setupMessage(LiveConnectRequest request) {
        String model = request.model() == null || request.model().isBlank() ? "" : request.model().strip();
        if (!model.startsWith("models/")) {
            model = "models/" + model;
        }

        Map<String, Object> query = new LinkedHashMap<>();
        query.put("type", "STRING");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", query);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);
        parameters.put("required", List.of("query"));

        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", "lookup_lore");
        function.put("description", "Поиск по лору кампании по текстовому запросу");
        function.put("parameters", parameters);
        function.put("behavior", "NON_BLOCKING");

        Map<String, Object> tools = new LinkedHashMap<>();
        tools.put("functionDeclarations", List.of(function));

        Map<String, Object> resumption = new LinkedHashMap<>();
        if (request.resumptionHandle() != null && !request.resumptionHandle().isBlank()) {
            resumption.put("handle", request.resumptionHandle());
        }

        Map<String, Object> generationConfig = new LinkedHashMap<>();
        generationConfig.put("responseModalities", List.of("AUDIO"));

        Map<String, Object> setup = new LinkedHashMap<>();
        setup.put("model", model);
        setup.put("generationConfig", generationConfig);
        setup.put("inputAudioTranscription", Map.of());
        setup.put("outputAudioTranscription", Map.of());
        setup.put("systemInstruction", Map.of("parts", List.of(Map.of("text", request.systemInstruction()))));
        setup.put("tools", List.of(tools));
        setup.put("sessionResumption", resumption);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("setup", setup);
        return JSON.writeValueAsString(root);
    }

    private final class LiveSocket implements LiveUpstream, WebSocket.Listener {

        private final LiveConnectRequest request;
        private final LiveListener listener;
        private final CompletableFuture<WebSocket> ready = new CompletableFuture<>();
        private final AtomicBoolean stopped = new AtomicBoolean();
        private final AtomicBoolean terminal = new AtomicBoolean();
        private final Object sendLock = new Object();
        private final StringBuilder textBuffer = new StringBuilder();
        private final ByteArrayOutputStream binaryBuffer = new ByteArrayOutputStream();
        private CompletableFuture<Void> sendTail = CompletableFuture.completedFuture(null);
        private volatile CompletableFuture<WebSocket> connectFuture;

        private LiveSocket(LiveConnectRequest request, LiveListener listener) {
            this.request = request;
            this.listener = listener;
        }

        private void start() {
            WebSocket.Builder builder = httpClient.newWebSocketBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .header("x-goog-api-key", apiKey);
            connectFuture = builder.buildAsync(endpoint, this);
            connectFuture.whenComplete((socket, error) -> {
                if (error != null) {
                    ready.completeExceptionally(error);
                    if (!stopped.get()) {
                        notifyError(error);
                    }
                }
            });
        }

        @Override
        public CompletableFuture<Void> sendText(String text) {
            return ready.thenCompose(socket -> {
                if (stopped.get()) {
                    return CompletableFuture.failedFuture(new IllegalStateException("Live upstream is closed"));
                }
                return enqueue(socket, text);
            });
        }

        private CompletableFuture<Void> enqueue(WebSocket socket, String text) {
            synchronized (sendLock) {
                CompletableFuture<Void> next = sendTail.thenCompose(
                    ignored -> socket.sendText(text, true).thenApply(sent -> (Void) null)
                );
                sendTail = next.handle((ignored, error) -> null);
                return next;
            }
        }

        @Override
        public void close() {
            if (!stopped.compareAndSet(false, true)) {
                return;
            }
            ready.whenComplete((socket, error) -> {
                if (socket != null) {
                    socket.sendClose(WebSocket.NORMAL_CLOSURE, "client closed").exceptionally(e -> null);
                }
            });
        }

        @Override
        public void abort() {
            if (!stopped.compareAndSet(false, true)) {
                return;
            }
            CompletableFuture<WebSocket> future = connectFuture;
            if (future != null && !future.isDone()) {
                future.cancel(true);
            }
            ready.whenComplete((socket, error) -> {
                if (socket != null) {
                    socket.abort();
                }
            });
        }

        @Override
        public void onOpen(WebSocket socket) {
            socket.request(1);
            enqueue(socket, setupMessage(request)).whenComplete((ignored, error) -> {
                if (error != null && !stopped.get()) {
                    notifyError(error);
                }
            });
            ready.complete(socket);
            try {
                listener.onOpen();
            } catch (RuntimeException ex) {
                notifyError(ex);
            }
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            textBuffer.append(data);
            if (last) {
                String message = textBuffer.toString();
                textBuffer.setLength(0);
                try {
                    listener.onText(message);
                } catch (RuntimeException ex) {
                    notifyError(ex);
                }
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket socket, java.nio.ByteBuffer data, boolean last) {
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            binaryBuffer.write(chunk, 0, chunk.length);
            if (last) {
                String message = new String(binaryBuffer.toByteArray(), StandardCharsets.UTF_8);
                binaryBuffer.reset();
                try {
                    listener.onText(message);
                } catch (RuntimeException ex) {
                    notifyError(ex);
                }
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
            ready.completeExceptionally(new IllegalStateException("Live upstream closed before open"));
            textBuffer.setLength(0);
            binaryBuffer.reset();
            if (terminal.compareAndSet(false, true)) {
                try {
                    listener.onClose(statusCode, reason);
                } catch (RuntimeException ignored) {
                    // Listener failures must not escape the WebSocket callback.
                }
            }
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            ready.completeExceptionally(error);
            textBuffer.setLength(0);
            binaryBuffer.reset();
            if (!stopped.get()) {
                notifyError(error);
            }
        }

        private void notifyError(Throwable error) {
            if (terminal.compareAndSet(false, true)) {
                try {
                    listener.onError(error);
                } catch (RuntimeException ignored) {
                    // Listener failures must not escape the WebSocket callback.
                }
            }
        }
    }
}
