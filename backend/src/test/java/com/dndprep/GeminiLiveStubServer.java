package com.dndprep;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.dndprep.GeminiStubServer.LiveConnection;
import com.dndprep.GeminiStubServer.LiveFrame;
import com.dndprep.GeminiStubServer.LiveHandshake;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loopback RFC 6455 WebSocket server that impersonates the Gemini Live `BidiGenerateContent` endpoint.
 *
 * <p>The server binds to `ws://127.0.0.1:0` on a plain {@link ServerSocket} (JDK {@code HttpServer} does
 * not expose the raw socket required for an HTTP Upgrade). It validates the `x-goog-api-key` header,
 * journals inbound frames, acknowledges `setup` with `setupComplete` and plays scripted server
 * scenarios (either queued programmatically or loaded from `backend/src/test/resources/ai/transcripts`).
 */
public final class GeminiLiveStubServer implements AutoCloseable {

    public static final String PATH =
        "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";
    public static final String DEFAULT_API_KEY = "test-gemini-key";

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final String SETUP_COMPLETE = "{\"setupComplete\":{}}";
    private static final int MAX_PAYLOAD = 16 * 1024 * 1024;
    private static final int OPCODE_CONTINUATION = 0x0;
    private static final int OPCODE_TEXT = 0x1;
    private static final int OPCODE_BINARY = 0x2;
    private static final int OPCODE_CLOSE = 0x8;
    private static final int OPCODE_PING = 0x9;
    private static final int OPCODE_PONG = 0xA;
    private static final List<String> INBOUND_TYPES =
        List.of("setup", "realtimeInput", "clientContent", "toolResponse", "contextUpdate");
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final JsonNode EMPTY_OBJECT = JSON.readTree("{}");

    private final ServerSocket serverSocket;
    private final GeminiStubServer rest;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Object monitor = new Object();
    private final Object stepLock = new Object();
    private final List<LiveFrame> frames = new CopyOnWriteArrayList<>();
    private final List<LiveConnection> connections = new CopyOnWriteArrayList<>();
    private final List<LiveHandshake> handshakes = new CopyOnWriteArrayList<>();
    private final List<Connection> openConnections = new CopyOnWriteArrayList<>();
    private final List<Step> steps = new ArrayList<>();
    private final AtomicInteger connectionIds = new AtomicInteger();
    private final AtomicInteger handshakeIds = new AtomicInteger();

    private volatile String expectedApiKey = DEFAULT_API_KEY;
    private volatile boolean autoSetupComplete = true;
    private volatile boolean closed;
    private int failNextHandshakeCount;
    private int failNextHandshakeStatus = 500;
    private int failAfterAccepted = -1;
    private int failAfterStatus = 503;

    GeminiLiveStubServer(GeminiStubServer rest) {
        this.rest = rest;
        try {
            serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        executor.submit(this::acceptLoop);
    }

    public String baseUrl() {
        return "ws://127.0.0.1:" + serverSocket.getLocalPort();
    }

    public String url() {
        return baseUrl() + PATH;
    }

    public String httpBaseUrl() {
        return "http://127.0.0.1:" + serverSocket.getLocalPort();
    }

    public void expectApiKey(String apiKey) {
        expectedApiKey = Objects.requireNonNull(apiKey, "apiKey");
    }

    public void setAutoSetupComplete(boolean enabled) {
        autoSetupComplete = enabled;
    }

    /** Rejects the next {@code count} WebSocket upgrades with the given HTTP status (e.g. 401, 500, 503). */
    public void failNextHandshakes(int count, int httpStatus) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
        synchronized (monitor) {
            failNextHandshakeCount = count;
            failNextHandshakeStatus = httpStatus;
        }
    }

    /** Once {@code acceptedConnections} upgrades succeeded, rejects every later upgrade with {@code httpStatus}. */
    public void failHandshakesAfter(int acceptedConnections, int httpStatus) {
        if (acceptedConnections < 0) {
            throw new IllegalArgumentException("acceptedConnections must be >= 0");
        }
        synchronized (monitor) {
            failAfterAccepted = acceptedConnections;
            failAfterStatus = httpStatus;
        }
    }

    public void enqueueScenario(JsonNode scenario) {
        JsonNode stepsNode = scenario.at("/steps");
        if (!stepsNode.isArray()) {
            return;
        }
        for (JsonNode stepNode : stepsNode) {
            String trigger = text(stepNode.at("/trigger"));
            if (trigger == null || trigger.isBlank()) {
                throw new IllegalArgumentException("Scenario step is missing trigger");
            }
            List<String> messages = new ArrayList<>();
            JsonNode sendNode = stepNode.at("/send");
            if (sendNode.isArray()) {
                for (JsonNode message : sendNode) {
                    messages.add(json(message));
                }
            } else if (sendNode.isObject()) {
                messages.add(json(sendNode));
            }
            String action = text(stepNode.at("/action"));
            JsonNode codeNode = stepNode.at("/code");
            int code = codeNode.isMissingNode() || codeNode.isNull() ? 1011 : codeNode.intValue();
            String reason = text(stepNode.at("/reason"));
            JsonNode repeatNode = stepNode.at("/repeat");
            boolean repeat = !repeatNode.isMissingNode() && !repeatNode.isNull() && repeatNode.asBoolean();
            addStep(new Step(trigger, List.copyOf(messages), action, code, reason == null ? "" : reason, repeat));
        }
    }

    public void enqueueMessages(String trigger, String... messages) {
        enqueueMessages(trigger, List.of(messages));
    }

    public void enqueueMessages(String trigger, List<String> messages) {
        List<String> validated = new ArrayList<>();
        for (String message : messages) {
            JSON.readTree(message);
            validated.add(message);
        }
        addStep(new Step(trigger, List.copyOf(validated), null, 0, "", false));
    }

    public void enqueueDrop(String trigger) {
        addStep(new Step(trigger, List.of(), "drop", 0, "", false));
    }

    public void enqueueClose(String trigger, int closeCode, String reason) {
        addStep(new Step(trigger, List.of(), "close", closeCode, reason == null ? "" : reason, false));
    }

    private void addStep(Step step) {
        synchronized (stepLock) {
            steps.add(step);
        }
    }

    public List<LiveFrame> frames() {
        return List.copyOf(frames);
    }

    public List<LiveFrame> frames(String type) {
        return frames.stream().filter(frame -> frame.type().equals(type)).toList();
    }

    public List<LiveConnection> connections() {
        return List.copyOf(connections);
    }

    public List<LiveHandshake> handshakeAttempts() {
        return List.copyOf(handshakes);
    }

    public int openConnectionCount() {
        return openConnections.size();
    }

    public boolean sendToLatest(String message) {
        Connection latest = latestConnection();
        if (latest == null) {
            return false;
        }
        return latest.sendText(message);
    }

    /** Sends a UTF-8 JSON message as a single WebSocket binary frame to the latest connection. */
    public boolean sendBinaryToLatest(String message) {
        Connection latest = latestConnection();
        if (latest == null) {
            return false;
        }
        return latest.sendFrame(OPCODE_BINARY, message.getBytes(UTF_8));
    }

    /** Sends a binary message split into fragmented WebSocket frames to the latest connection. */
    public boolean sendBinaryFragmentsToLatest(String... parts) {
        Connection latest = latestConnection();
        if (latest == null) {
            return false;
        }
        return latest.sendFragments(OPCODE_BINARY, parts);
    }

    /** Sends a text message split into fragmented WebSocket frames to the latest connection. */
    public boolean sendTextFragmentsToLatest(String... parts) {
        Connection latest = latestConnection();
        if (latest == null) {
            return false;
        }
        return latest.sendFragments(OPCODE_TEXT, parts);
    }

    private Connection latestConnection() {
        List<Connection> snapshot = List.copyOf(openConnections);
        if (snapshot.isEmpty()) {
            return null;
        }
        return snapshot.stream().max((a, b) -> Integer.compare(a.id, b.id)).orElseThrow();
    }

    public int broadcast(String message) {
        int sent = 0;
        for (Connection connection : List.copyOf(openConnections)) {
            if (connection.sendText(message)) {
                sent++;
            }
        }
        return sent;
    }

    public void dropAll() {
        for (Connection connection : List.copyOf(openConnections)) {
            connection.drop();
        }
    }

    public void closeAll(int closeCode, String reason) {
        for (Connection connection : List.copyOf(openConnections)) {
            connection.closeWithFrame(closeCode, reason);
        }
    }

    public LiveFrame awaitEvent(Predicate<LiveFrame> predicate, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (monitor) {
            while (true) {
                for (LiveFrame frame : frames) {
                    if (predicate.test(frame)) {
                        return frame;
                    }
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new AssertionError("Timed out after " + timeout
                        + " waiting for Gemini Live stub event; frames=" + summarizeFrames());
                }
                try {
                    monitor.wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Interrupted waiting for Gemini Live stub event", e);
                }
            }
        }
    }

    public void awaitFrameCount(String type, int expected, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (monitor) {
            while (frames.stream().filter(frame -> frame.type().equals(type)).count() < expected) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new AssertionError("Timed out after " + timeout + " waiting for " + expected
                        + " '" + type + "' Gemini Live frames; frames=" + summarizeFrames());
                }
                try {
                    monitor.wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Interrupted waiting for Gemini Live frames", e);
                }
            }
        }
    }

    public void awaitConnectionCount(int expected, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (monitor) {
            while (connections.size() < expected) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new AssertionError("Timed out after " + timeout + " waiting for " + expected
                        + " Gemini Live connections; accepted=" + connections.size()
                        + ", attempts=" + handshakes.size());
                }
                try {
                    monitor.wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Interrupted waiting for Gemini Live connections", e);
                }
            }
        }
    }

    public static JsonNode loadFixture(String name) {
        String resource = name.endsWith(".json") ? name : name + ".json";
        String path = "/ai/transcripts/" + resource;
        try (InputStream in = GeminiLiveStubServer.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalArgumentException("Missing live scenario fixture: " + path);
            }
            return JSON.readTree(new String(in.readAllBytes(), UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read fixture " + path, e);
        }
    }

    public void reset() {
        synchronized (monitor) {
            frames.clear();
            connections.clear();
            handshakes.clear();
            expectedApiKey = DEFAULT_API_KEY;
            autoSetupComplete = true;
            failNextHandshakeCount = 0;
            failNextHandshakeStatus = 500;
            failAfterAccepted = -1;
            failAfterStatus = 503;
            connectionIds.set(0);
            handshakeIds.set(0);
        }
        synchronized (stepLock) {
            steps.clear();
        }
        dropAll();
    }

    @Override
    public void close() {
        closed = true;
        try {
            serverSocket.close();
        } catch (IOException ignored) {
            // Closing the listener; nothing to report.
        }
        dropAll();
        executor.shutdownNow();
    }

    private void acceptLoop() {
        while (!closed && !serverSocket.isClosed()) {
            try {
                Socket socket = serverSocket.accept();
                executor.submit(() -> handleSocket(socket));
            } catch (IOException e) {
                if (!closed && !serverSocket.isClosed()) {
                    // Transient accept failure; keep serving.
                    continue;
                }
                return;
            }
        }
    }

    private void handleSocket(Socket socket) {
        int attemptId = handshakeIds.incrementAndGet();
        String method = "";
        String target = "";
        String path = "";
        Map<String, String> headers = Map.of();
        boolean recorded = false;
        try {
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            RequestHead head = readRequestHead(in);
            method = head.method();
            target = head.target();
            path = head.path();
            headers = head.headers();

            if ("POST".equalsIgnoreCase(method) && path.startsWith("/v1beta/")) {
                recorded = true;
                handleRest(socket, in, out, head);
                return;
            }

            int rejectStatus = validateHandshake(head);
            if (rejectStatus != 0) {
                recordHandshake(new LiveHandshake(attemptId, method, path, headers, false, rejectStatus));
                writeHttpError(out, rejectStatus);
                socket.close();
                return;
            }

            String accept = webSocketAccept(head.headers().get("sec-websocket-key"));
            int connectionId = connectionIds.incrementAndGet();
            Connection connection = new Connection(connectionId, socket, in, out);
            LiveConnection liveConnection = new LiveConnection(connectionId, path, headers);
            synchronized (monitor) {
                connections.add(liveConnection);
                openConnections.add(connection);
                handshakes.add(new LiveHandshake(attemptId, method, path, headers, true, 101));
                monitor.notifyAll();
            }
            recorded = true;

            String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
            try {
                out.write(response.getBytes(UTF_8));
                out.flush();
            } catch (IOException e) {
                connection.closeQuietly();
                return;
            }

            dispatch(connection, "connect");
            readLoop(connection);
        } catch (IOException e) {
            if (!recorded) {
                recordHandshake(new LiveHandshake(attemptId, method, path, headers, false, 400));
            }
            closeQuietly(socket);
        }
    }

    /** Serves REST generateContent/embedContent requests on the Live port so one base URL works for both. */
    private void handleRest(Socket socket, InputStream in, OutputStream out, RequestHead head) throws IOException {
        int contentLength = 0;
        String rawLength = header(head.headers(), "content-length");
        if (rawLength != null && !rawLength.isBlank()) {
            try {
                contentLength = Integer.parseInt(rawLength.trim());
            } catch (NumberFormatException ignored) {
                contentLength = 0;
            }
        }
        byte[] body = contentLength > 0 ? readFully(in, contentLength) : new byte[0];
        GeminiStubServer.RestResponse response;
        try {
            response = rest.respondRest(head.method(), head.path(), new String(body, UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted handling REST request", e);
        }
        String statusBlock = "HTTP/1.1 " + response.status() + " " + reasonPhrase(response.status()) + "\r\n"
            + "Content-Type: application/json\r\n"
            + "Content-Length: " + response.body().length + "\r\n"
            + "Connection: close\r\n\r\n";
        try {
            out.write(statusBlock.getBytes(UTF_8));
            out.write(response.body());
            out.flush();
        } finally {
            closeQuietly(socket);
        }
    }

    private static String reasonPhrase(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 429 -> "Too Many Requests";
            case 500 -> "Internal Server Error";
            case 503 -> "Service Unavailable";
            default -> "Error";
        };
    }

    private void recordHandshake(LiveHandshake handshake) {
        synchronized (monitor) {
            handshakes.add(handshake);
            monitor.notifyAll();
        }
    }

    private int validateHandshake(RequestHead head) {
        if (!"GET".equalsIgnoreCase(head.method())) {
            return 405;
        }
        String upgrade = header(head.headers(), "upgrade");
        String connection = header(head.headers(), "connection");
        String version = header(head.headers(), "sec-websocket-version");
        String key = header(head.headers(), "sec-websocket-key");
        if (upgrade == null || !upgrade.toLowerCase(Locale.ROOT).contains("websocket")
            || connection == null || !connection.toLowerCase(Locale.ROOT).contains("upgrade")
            || !"13".equals(version) || key == null || key.isBlank()) {
            return 400;
        }
        if (!PATH.equals(head.path())) {
            return 404;
        }
        String apiKey = header(head.headers(), "x-goog-api-key");
        if (apiKey == null || apiKey.isBlank()) {
            return 401;
        }
        if (!Objects.equals(apiKey, expectedApiKey)) {
            return 403;
        }
        synchronized (monitor) {
            if (failNextHandshakeCount > 0) {
                failNextHandshakeCount--;
                return failNextHandshakeStatus;
            }
            if (failAfterAccepted >= 0 && connections.size() >= failAfterAccepted) {
                return failAfterStatus;
            }
        }
        return 0;
    }

    private void dispatch(Connection connection, String trigger) {
        List<Step> matched = new ArrayList<>();
        synchronized (stepLock) {
            Step next = null;
            List<Step> repeating = new ArrayList<>();
            Iterator<Step> iterator = steps.iterator();
            while (iterator.hasNext()) {
                Step step = iterator.next();
                boolean matches = step.trigger().equals(trigger)
                    || (!"connect".equals(trigger) && "*".equals(step.trigger()));
                if (!matches) {
                    continue;
                }
                if (step.repeat()) {
                    repeating.add(step);
                } else if (next == null) {
                    next = step;
                    iterator.remove();
                }
            }
            if (next != null) {
                matched.add(next);
            }
            matched.addAll(repeating);
        }
        for (Step step : matched) {
            if (!connection.open) {
                return;
            }
            for (String message : step.messages()) {
                connection.sendText(message);
            }
            if ("drop".equals(step.action())) {
                connection.drop();
            } else if ("close".equals(step.action())) {
                connection.closeWithFrame(step.closeCode(), step.closeReason());
            }
        }
    }

    private void readLoop(Connection connection) {
        try {
            InputStream in = connection.in;
            ByteArrayOutputStream fragments = null;
            int fragmentOpcode = -1;
            while (connection.open) {
                int b0 = in.read();
                if (b0 < 0) {
                    break;
                }
                int b1 = in.read();
                if (b1 < 0) {
                    break;
                }
                boolean fin = (b0 & 0x80) != 0;
                int rsv = b0 & 0x70;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long length = b1 & 0x7F;
                if (rsv != 0) {
                    protocolError(connection, 1002, "RSV bits must be zero");
                    return;
                }
                if (!masked) {
                    protocolError(connection, 1002, "Client frames must be masked");
                    return;
                }
                if (length == 126) {
                    length = readUnsignedShort(in);
                } else if (length == 127) {
                    length = readUnsignedLong(in);
                }
                if (length < 0 || length > MAX_PAYLOAD) {
                    protocolError(connection, 1009, "Frame payload too large");
                    return;
                }
                byte[] mask = readFully(in, 4);
                byte[] payload = readFully(in, (int) length);
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= mask[i % 4];
                }

                if (opcode >= 0x8) {
                    if (!fin || payload.length > 125) {
                        protocolError(connection, 1002, "Invalid control frame");
                        return;
                    }
                    switch (opcode) {
                        case OPCODE_CLOSE -> {
                            byte[] echo = payload.length >= 2 ? payload : closePayload(1000, "");
                            connection.sendFrame(OPCODE_CLOSE, echo);
                            return;
                        }
                        case OPCODE_PING -> connection.sendFrame(OPCODE_PONG, payload);
                        case OPCODE_PONG -> {
                            // Ignore unsolicited pongs.
                        }
                        default -> {
                            protocolError(connection, 1002, "Unknown control opcode");
                            return;
                        }
                    }
                    continue;
                }

                if (opcode == OPCODE_CONTINUATION) {
                    if (fragments == null) {
                        protocolError(connection, 1002, "Unexpected continuation frame");
                        return;
                    }
                    fragments.write(payload);
                    if (fin) {
                        handleMessage(connection, fragmentOpcode, fragments.toByteArray());
                        fragments = null;
                        fragmentOpcode = -1;
                    }
                } else if (opcode == OPCODE_TEXT || opcode == OPCODE_BINARY) {
                    if (fragments != null) {
                        protocolError(connection, 1002, "Fragmented message in progress");
                        return;
                    }
                    if (fin) {
                        handleMessage(connection, opcode, payload);
                    } else {
                        fragmentOpcode = opcode;
                        fragments = new ByteArrayOutputStream();
                        fragments.write(payload);
                    }
                } else {
                    protocolError(connection, 1002, "Unknown data opcode");
                    return;
                }
            }
        } catch (IOException ignored) {
            // Peer closed or connection dropped by the test; treated as a disconnect.
        } finally {
            connection.open = false;
            openConnections.remove(connection);
            closeQuietly(connection.socket);
        }
    }

    private void handleMessage(Connection connection, int opcode, byte[] payload) {
        if (opcode == OPCODE_TEXT) {
            String text = new String(payload, UTF_8);
            JsonNode json;
            try {
                json = JSON.readTree(text);
                if (json == null || json.isMissingNode() || json.isNull()) {
                    json = EMPTY_OBJECT;
                }
            } catch (RuntimeException e) {
                json = EMPTY_OBJECT;
            }
            String type = frameType(json);
            int audioBytes = audioBytes(json, type);
            addFrame(new LiveFrame(connection.id, type, json, text, audioBytes));
            if ("setup".equals(type) && autoSetupComplete) {
                connection.sendText(SETUP_COMPLETE);
            }
            dispatch(connection, type);
        } else {
            addFrame(new LiveFrame(connection.id, "binary", EMPTY_OBJECT,
                Base64.getEncoder().encodeToString(payload), payload.length));
            dispatch(connection, "binary");
        }
    }

    private void addFrame(LiveFrame frame) {
        synchronized (monitor) {
            frames.add(frame);
            monitor.notifyAll();
        }
    }

    private static String frameType(JsonNode json) {
        for (String type : INBOUND_TYPES) {
            if (json.has(type)) {
                return type;
            }
        }
        return "other";
    }

    private static int audioBytes(JsonNode json, String type) {
        if (!"realtimeInput".equals(type)) {
            return 0;
        }
        int total = 0;
        JsonNode audio = json.at("/realtimeInput/audio/data");
        if (audio.isString()) {
            total += decodedLength(audio.asString());
        }
        JsonNode chunks = json.at("/realtimeInput/mediaChunks");
        if (chunks.isArray()) {
            for (JsonNode chunk : chunks) {
                JsonNode data = chunk.at("/data");
                if (data.isString()) {
                    total += decodedLength(data.asString());
                }
            }
        }
        return total;
    }

    private static int decodedLength(String base64) {
        try {
            return Base64.getDecoder().decode(base64).length;
        } catch (IllegalArgumentException e) {
            return 0;
        }
    }

    private String summarizeFrames() {
        return frames.stream()
            .map(frame -> frame.type() + "@" + frame.connectionId())
            .toList()
            .toString();
    }

    private static RequestHead readRequestHead(InputStream in) throws IOException {
        String requestLine = readLine(in);
        if (requestLine == null || requestLine.isBlank()) {
            throw new IOException("Empty HTTP request");
        }
        String[] parts = requestLine.split(" ");
        String method = parts.length > 0 ? parts[0] : "";
        String target = parts.length > 1 ? parts[1] : "";
        String path = target;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        Map<String, String> headers = new LinkedHashMap<>();
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            headers.merge(name, value, (existing, added) -> existing + ", " + added);
        }
        return new RequestHead(method, target, path, headers);
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) {
                return buffer.size() == 0 ? null : buffer.toString(UTF_8);
            }
            if (b == '\n') {
                byte[] bytes = buffer.toByteArray();
                int length = bytes.length;
                if (length > 0 && bytes[length - 1] == '\r') {
                    length--;
                }
                return new String(bytes, 0, length, UTF_8);
            }
            buffer.write(b);
        }
    }

    private static void writeHttpError(OutputStream out, int status) throws IOException {
        String reason = switch (status) {
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 500 -> "Internal Server Error";
            case 503 -> "Service Unavailable";
            default -> "Error";
        };
        String body = "{\"error\":{\"code\":" + status + ",\"message\":\"Stub live handshake rejected\"}}";
        String response = "HTTP/1.1 " + status + " " + reason + "\r\n"
            + "Content-Type: application/json\r\n"
            + "Content-Length: " + body.getBytes(UTF_8).length + "\r\n"
            + "Connection: close\r\n\r\n"
            + body;
        out.write(response.getBytes(UTF_8));
        out.flush();
    }

    private static String webSocketAccept(String key) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] digest = sha1.digest((key + WS_GUID).getBytes(UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    private static String header(Map<String, String> headers, String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }

    private static String text(JsonNode node) {
        return node.isMissingNode() || node.isNull() ? null : node.asString();
    }

    private static String json(JsonNode node) {
        return JSON.writeValueAsString(node);
    }

    private void protocolError(Connection connection, int code, String reason) {
        connection.closeWithFrame(code, reason);
    }

    private static int readUnsignedShort(InputStream in) throws IOException {
        int hi = in.read();
        int lo = in.read();
        if (hi < 0 || lo < 0) {
            throw new IOException("Unexpected end of stream");
        }
        return (hi << 8) | lo;
    }

    private static long readUnsignedLong(InputStream in) throws IOException {
        long value = 0;
        for (int i = 0; i < 8; i++) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("Unexpected end of stream");
            }
            value = (value << 8) | (b & 0xFFL);
        }
        if (value < 0) {
            throw new IOException("Invalid 64-bit frame length");
        }
        return value;
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        byte[] bytes = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(bytes, offset, length - offset);
            if (read < 0) {
                throw new IOException("Unexpected end of stream");
            }
            offset += read;
        }
        return bytes;
    }

    private static byte[] closePayload(int code, String reason) {
        byte[] reasonBytes = reason == null ? new byte[0] : reason.getBytes(UTF_8);
        int reasonLength = Math.min(reasonBytes.length, 123);
        byte[] payload = new byte[2 + reasonLength];
        payload[0] = (byte) ((code >> 8) & 0xFF);
        payload[1] = (byte) (code & 0xFF);
        if (reasonLength > 0) {
            System.arraycopy(reasonBytes, 0, payload, 2, reasonLength);
        }
        return payload;
    }

    private static void closeQuietly(Socket socket) {
        try {
            if (!socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
            // Best effort cleanup.
        }
    }

    private record RequestHead(String method, String target, String path, Map<String, String> headers) {
    }

    private record Step(
        String trigger,
        List<String> messages,
        String action,
        int closeCode,
        String closeReason,
        boolean repeat
    ) {
    }

    private final class Connection {

        private final int id;
        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;
        private final Object writeLock = new Object();
        private volatile boolean open = true;

        private Connection(int id, Socket socket, InputStream in, OutputStream out) {
            this.id = id;
            this.socket = socket;
            this.in = in;
            this.out = out;
        }

        private boolean sendText(String message) {
            return sendFrame(OPCODE_TEXT, message.getBytes(UTF_8));
        }

        private boolean sendFrame(int opcode, byte[] payload) {
            return sendFrame(opcode, payload, true);
        }

        private boolean sendFragments(int opcode, String... parts) {
            synchronized (writeLock) {
                if (!open || socket.isClosed()) {
                    return false;
                }
                try {
                    for (int i = 0; i < parts.length; i++) {
                        int frameOpcode = i == 0 ? opcode : OPCODE_CONTINUATION;
                        boolean fin = i == parts.length - 1;
                        byte[] payload = parts[i].getBytes(UTF_8);
                        writeFrameHeader(frameOpcode, payload.length, fin);
                        out.write(payload);
                    }
                    out.flush();
                    return true;
                } catch (IOException e) {
                    open = false;
                    return false;
                }
            }
        }

        private boolean sendFrame(int opcode, byte[] payload, boolean fin) {
            synchronized (writeLock) {
                if (!open || socket.isClosed()) {
                    return false;
                }
                try {
                    writeFrameHeader(opcode, payload.length, fin);
                    out.write(payload);
                    out.flush();
                    return true;
                } catch (IOException e) {
                    open = false;
                    return false;
                }
            }
        }

        private void writeFrameHeader(int opcode, int length, boolean fin) throws IOException {
            out.write((fin ? 0x80 : 0x00) | opcode);
            if (length <= 125) {
                out.write(length);
            } else if (length <= 0xFFFF) {
                out.write(126);
                out.write((length >> 8) & 0xFF);
                out.write(length & 0xFF);
            } else {
                out.write(127);
                long longLength = length;
                for (int shift = 56; shift >= 0; shift -= 8) {
                    out.write((int) ((longLength >> shift) & 0xFF));
                }
            }
        }

        private void closeWithFrame(int code, String reason) {
            if (!open) {
                return;
            }
            sendFrame(OPCODE_CLOSE, closePayload(code, reason));
            open = false;
            openConnections.remove(this);
            GeminiLiveStubServer.closeQuietly(socket);
        }

        private void closeQuietly() {
            open = false;
            openConnections.remove(this);
            GeminiLiveStubServer.closeQuietly(socket);
        }

        private void drop() {
            if (!open) {
                return;
            }
            open = false;
            try {
                socket.setSoLinger(true, 0);
            } catch (IOException ignored) {
                // Fall back to a plain close.
            }
            openConnections.remove(this);
            GeminiLiveStubServer.closeQuietly(socket);
        }
    }
}
