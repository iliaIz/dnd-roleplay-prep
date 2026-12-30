package com.dndprep;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Raw JDK WebSocket client for voice lifecycle and audio tests against the real HTTP server port. */
public final class VoiceWsTestClient implements AutoCloseable {

    public static final String ALLOWED_ORIGIN = "http://localhost:5173";
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    private static final HttpClient CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build();

    private final WebSocket socket;
    private final Listener listener;

    private VoiceWsTestClient(WebSocket socket, Listener listener) {
        this.socket = socket;
        this.listener = listener;
    }

    public static VoiceWsTestClient connect(int port, String sessionId, String cookie, String origin)
        throws Exception {
        URI uri = URI.create("ws://127.0.0.1:" + port + "/ws/voice/" + sessionId);
        WebSocket.Builder builder = CLIENT.newWebSocketBuilder()
            .connectTimeout(Duration.ofSeconds(5));
        if (cookie != null) {
            builder.header("Cookie", "DNDPREP_SESSION=" + cookie);
        }
        if (origin != null) {
            builder.header("Origin", origin);
        }
        Listener listener = new Listener();
        try {
            WebSocket socket = builder.buildAsync(uri, listener).get(10, TimeUnit.SECONDS);
            return new VoiceWsTestClient(socket, listener);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new AssertionError("WebSocket handshake failed", cause);
        }
    }

    public static int handshakeStatus(int port, String sessionId, String cookie, String origin) {
        try {
            VoiceWsTestClient client = connect(port, sessionId, cookie, origin);
            client.close();
            return 101;
        } catch (Throwable ex) {
            Throwable cause = ex;
            while (cause != null) {
                if (cause instanceof WebSocketHandshakeException handshake) {
                    return handshake.getResponse().statusCode();
                }
                cause = cause.getCause();
            }
            if (ex instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (ex instanceof Error error) {
                throw error;
            }
            throw new AssertionError("WebSocket handshake did not fail with an HTTP response", ex);
        }
    }

    public JsonNode nextMessage() {
        return nextMessage(DEFAULT_TIMEOUT);
    }

    public JsonNode nextMessage(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            Inbound event = awaitEvent(deadline);
            if (!event.isBinary()) {
                return JSON.readTree(event.text());
            }
        }
    }

    public String nextStatus() {
        return nextStatus(DEFAULT_TIMEOUT);
    }

    public String nextStatus(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            Inbound event = awaitEvent(deadline);
            if (event.isBinary()) {
                continue;
            }
            JsonNode node = JSON.readTree(event.text());
            JsonNode type = node.get("type");
            if (type != null && "session_status".equals(type.asString())) {
                JsonNode state = node.get("state");
                return state == null ? "" : state.asString();
            }
        }
    }

    public Inbound nextEvent() {
        return nextEvent(DEFAULT_TIMEOUT);
    }

    public Inbound nextEvent(Duration timeout) {
        return awaitEvent(System.nanoTime() + timeout.toNanos());
    }

    /** Returns the next inbound event or {@code null} if none arrives before the timeout. */
    public Inbound pollEvent(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            return null;
        }
        try {
            return listener.inbound.poll(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for WebSocket message", ex);
        }
    }

    public int awaitClosed() {
        return awaitClosed(DEFAULT_TIMEOUT);
    }

    public int awaitClosed(Duration timeout) {
        try {
            return listener.closed.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception ex) {
            throw new AssertionError("WebSocket did not close within " + timeout, ex);
        }
    }

    public void sendText(String text) {
        socket.sendText(text, true).join();
    }

    public void sendBinary(byte[] payload) {
        socket.sendBinary(ByteBuffer.wrap(payload), true).join();
    }

    public void sendClose() {
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "client closed").join();
    }

    public void abort() {
        socket.abort();
    }

    @Override
    public void close() {
        try {
            socket.abort();
        } catch (RuntimeException ignored) {
            // Best effort cleanup.
        }
    }

    private Inbound awaitEvent(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) {
            throw new AssertionError("Timed out waiting for WebSocket message");
        }
        try {
            Inbound event = listener.inbound.poll(remaining, TimeUnit.NANOSECONDS);
            if (event == null) {
                throw new AssertionError("Timed out waiting for WebSocket message");
            }
            return event;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for WebSocket message", ex);
        }
    }

    /** One inbound text JSON frame or binary audio frame. */
    public record Inbound(String text, byte[] binary) {
        public boolean isBinary() {
            return binary != null;
        }
    }

    private static final class Listener implements WebSocket.Listener {

        private final BlockingQueue<Inbound> inbound = new LinkedBlockingQueue<>();
        private final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder buffer = new StringBuilder();
        private final ByteArrayOutputStream binaryBuffer = new ByteArrayOutputStream();
        private volatile String closeReason = "";

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String text = buffer.toString();
                buffer.setLength(0);
                inbound.add(new Inbound(text, null));
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            binaryBuffer.write(chunk, 0, chunk.length);
            if (last) {
                inbound.add(new Inbound(null, binaryBuffer.toByteArray()));
                binaryBuffer.reset();
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closeReason = reason;
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.complete(-1);
        }
    }
}
