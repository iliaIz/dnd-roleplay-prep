package com.dndprep.ai.internal;

import com.dndprep.ai.internal.GeminiLiveTransport.LiveConnectRequest;
import com.dndprep.ai.internal.GeminiLiveTransport.LiveListener;
import com.dndprep.ai.internal.GeminiLiveTransport.LiveUpstream;
import com.dndprep.campaign.LoreSearchPort;
import com.dndprep.prep.PrepSessionCommand;
import com.dndprep.prep.PrepSessionStatus;
import com.dndprep.prep.TranscriptTurnInput;
import com.dndprep.prep.TranscriptTurnRole;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Owns live voice client sessions and maps them onto Gemini Live upstream connections. */
@Component
class LiveVoiceGateway {

    private static final Logger log = LoggerFactory.getLogger(LiveVoiceGateway.class);
    private static final String DEFAULT_LIVE_MODEL = "gemini-3.8-live";
    private static final int CLOSE_INTERNAL_ERROR = 1011;
    private static final int CLOSE_POLICY_VIOLATION = 1003;
    private static final int MAX_BINARY_FRAME_BYTES = 4096;
    private static final int DOWNSTREAM_FRAME_BYTES = 960;
    private static final int MAX_TRANSCRIPT_TURNS = 200;
    private static final int MAX_TURN_CHARS = 4000;
    private static final String UPSTREAM_AUDIO_MIME = "audio/pcm;rate=16000";
    private static final String BARGE_IN_JSON = "{\"type\":\"barge_in\"}";
    private static final String AUDIO_STREAM_END_JSON = "{\"realtimeInput\":{\"audioStreamEnd\":true}}";
    private static final long SEND_WAIT_SECONDS = 10L;
    private static final int LORE_RESULT_LIMIT = 3;
    private static final int LORE_BLOCK_MAX_CHARS = 1200;
    private static final int MAX_RECONNECT_ATTEMPTS = 3;
    private static final long[] RECONNECT_BACKOFF_MS = {250L, 500L, 1000L};
    private static final String ABSENCE_TEXT = "Сведений не найдено.";

    private final GeminiLiveTransport transport;
    private final TextGenerationGateway textGateway;
    private final PrepSessionCommand prep;
    private final ContextAssembler contextAssembler;
    private final LoreSearchPort loreSearch;
    private final PromptRegistry prompts;
    private final AiUsageLedgerRepository ledger;
    private final VoiceSessionRegistry registry;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate transactions;
    private final String liveModel;
    private final ConcurrentHashMap<UUID, VoiceConnection> connections = new ConcurrentHashMap<>();

    LiveVoiceGateway(
        GeminiLiveTransport transport,
        TextGenerationGateway textGateway,
        PrepSessionCommand prep,
        ContextAssembler contextAssembler,
        LoreSearchPort loreSearch,
        PromptRegistry prompts,
        AiUsageLedgerRepository ledger,
        VoiceSessionRegistry registry,
        JsonMapper jsonMapper,
        PlatformTransactionManager transactionManager,
        @Value("${app.ai.live-model:gemini-3.8-live}") String liveModel
    ) {
        this.transport = transport;
        this.textGateway = textGateway;
        this.prep = prep;
        this.contextAssembler = contextAssembler;
        this.loreSearch = loreSearch;
        this.prompts = prompts;
        this.ledger = ledger;
        this.registry = registry;
        this.jsonMapper = jsonMapper;
        this.transactions = new TransactionTemplate(transactionManager);
        this.liveModel = liveModel == null || liveModel.isBlank() ? DEFAULT_LIVE_MODEL : liveModel.strip();
    }

    void onConnected(
        WebSocketSession session,
        UUID ownerId,
        UUID sessionId,
        UUID campaignId,
        UUID characterId
    ) {
        VoiceConnection connection = new VoiceConnection(
            session, ownerId, sessionId, campaignId, characterId, System.nanoTime()
        );
        VoiceConnection existing = connections.putIfAbsent(sessionId, connection);
        if (existing != null) {
            log.warn("Voice connection already active sessionId={}", sessionId);
            closeClient(connection, CLOSE_INTERNAL_ERROR, "session already active");
            return;
        }
        try {
            if (!textGateway.isAvailable()) {
                log.info("Voice session rejected without AI key sessionId={} ownerId={}", sessionId, ownerId);
                if (connection.finalized.compareAndSet(false, true)) {
                    sendStatus(connection, "error");
                    closeClient(connection, CLOSE_INTERNAL_ERROR, "AI is not available");
                    cleanup(connection);
                }
                return;
            }
            sendStatus(connection, "connecting");
            String instruction = contextAssembler
                .assemble(ownerId, campaignId, characterId, prompts.text(PromptRegistry.LIVE_SCENE_V1))
                .text();
            UpstreamListener listener = new UpstreamListener(connection);
            synchronized (connection.connectLock) {
                connection.listener = listener;
                LiveUpstream upstream = transport.open(
                    new LiveConnectRequest(liveModel, instruction, null),
                    listener
                );
                listener.upstream = upstream;
                connection.upstream = upstream;
            }
            if (!connection.finalized.get()) {
                startPumps(connection);
            }
            log.info("Voice session connecting sessionId={} ownerId={}", sessionId, ownerId);
        } catch (RuntimeException ex) {
            log.warn("Voice upstream start failed sessionId={} error={}", sessionId, ex.getClass().getSimpleName());
            handleUpstreamFailure(connection);
        }
    }

    void onClientText(WebSocketSession session, String payload) {
        VoiceConnection connection = connectionFor(session);
        if (connection == null || connection.finalized.get()) {
            return;
        }
        JsonNode message;
        try {
            message = jsonMapper.readTree(payload);
        } catch (RuntimeException ex) {
            log.warn("Ignoring malformed voice control JSON sessionId={}", connection.sessionId);
            return;
        }
        if (message == null || !message.isObject()) {
            log.warn("Ignoring non-object voice control event sessionId={}", connection.sessionId);
            return;
        }
        JsonNode typeNode = message.get("type");
        if (typeNode == null || !typeNode.isString() || typeNode.asString().isBlank()) {
            log.warn("Ignoring voice control event without type sessionId={}", connection.sessionId);
            return;
        }
        String type = typeNode.asString();
        if ("end_scene".equals(type)) {
            endScene(connection);
            return;
        }
        if ("mode_switch".equals(type)) {
            modeSwitch(connection, message);
            return;
        }
        if ("audio_stream_end".equals(type)) {
            audioStreamEnd(connection);
            return;
        }
        log.warn("Ignoring unknown voice control event sessionId={} type={}", connection.sessionId, type);
    }

    void onClientBinary(WebSocketSession session, byte[] payload) {
        VoiceConnection connection = connectionFor(session);
        if (connection == null || connection.finalized.get()) {
            return;
        }
        byte[] frame = payload == null ? new byte[0] : payload;
        if ((frame.length & 1) != 0 || frame.length > MAX_BINARY_FRAME_BYTES) {
            log.warn("Invalid voice binary frame sessionId={} bytes={}", connection.sessionId, frame.length);
            protocolViolation(connection);
            return;
        }
        connection.upstreamQueue.offerAudio(frame, 0L);
    }

    void onClientClosed(WebSocketSession session) {
        VoiceConnection connection = connectionFor(session);
        if (connection == null) {
            return;
        }
        finalizeCancelled(connection);
    }

    private @Nullable VoiceConnection connectionFor(WebSocketSession session) {
        UUID sessionId = uuid(session.getAttributes().get(VoiceHandshakeInterceptor.ATTR_SESSION_ID));
        if (sessionId == null) {
            return null;
        }
        VoiceConnection connection = connections.get(sessionId);
        if (connection == null || connection.clientSession != session) {
            return null;
        }
        return connection;
    }

    private void startPumps(VoiceConnection connection) {
        connection.upstreamPump = Thread.ofPlatform()
            .daemon(true)
            .name("voice-upstream-" + connection.sessionId)
            .start(() -> runUpstreamPump(connection));
        connection.downstreamPump = Thread.ofPlatform()
            .daemon(true)
            .name("voice-downstream-" + connection.sessionId)
            .start(() -> runDownstreamPump(connection));
    }

    private void runUpstreamPump(VoiceConnection connection) {
        while (!connection.finalized.get()) {
            VoiceAudioQueue.Entry entry;
            try {
                entry = connection.upstreamQueue.poll();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            if (entry == null || connection.finalized.get()) {
                return;
            }
            String payload;
            if (entry.isAudio()) {
                try {
                    payload = realtimeInputJson(entry.audio());
                } catch (RuntimeException ex) {
                    log.warn("Failed to encode voice audio frame sessionId={}", connection.sessionId);
                    continue;
                }
            } else {
                payload = entry.control();
            }
            boolean audio = entry.isAudio();
            int audioBytes = audio ? entry.audio().length : 0;
            while (!connection.finalized.get()) {
                LiveUpstream upstream = awaitUpstream(connection);
                if (upstream == null) {
                    return;
                }
                if (audio) {
                    // Count before the write completes so a concurrent finalize never misses a frame
                    // the upstream peer has already observed.
                    connection.bytesSentUpstream.addAndGet(audioBytes);
                }
                try {
                    upstream.sendText(payload).get(SEND_WAIT_SECONDS, TimeUnit.SECONDS);
                    break;
                } catch (InterruptedException ex) {
                    if (audio) {
                        connection.bytesSentUpstream.addAndGet(-audioBytes);
                    }
                    Thread.currentThread().interrupt();
                    return;
                } catch (ExecutionException | TimeoutException | RuntimeException ex) {
                    if (audio) {
                        connection.bytesSentUpstream.addAndGet(-audioBytes);
                    }
                    if (connection.finalized.get()) {
                        return;
                    }
                    log.warn(
                        "Voice upstream send failed sessionId={} error={}",
                        connection.sessionId,
                        ex.getClass().getSimpleName()
                    );
                    boolean active = handleActiveUpstreamBroken(connection, upstream);
                    if (!active) {
                        // The socket was replaced between reading the reference and sending;
                        // retry on the current upstream.
                        continue;
                    }
                    if (audio) {
                        // Drop the failed audio frame; later frames wait for the new upstream.
                        break;
                    }
                    // Control events are never dropped: retry once an upstream is available.
                }
            }
        }
    }

    private @Nullable LiveUpstream awaitUpstream(VoiceConnection connection) {
        synchronized (connection.connectLock) {
            while (!connection.finalized.get() && connection.upstream == null) {
                try {
                    connection.connectLock.wait(50L);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return connection.finalized.get() ? null : connection.upstream;
        }
    }

    private void runDownstreamPump(VoiceConnection connection) {
        while (!connection.finalized.get()) {
            VoiceAudioQueue.Entry entry;
            try {
                entry = connection.outgoingQueue.poll();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            if (entry == null || connection.finalized.get()) {
                return;
            }
            if (entry.isAudio()) {
                boolean sendFailed = false;
                synchronized (connection.sendLock) {
                    if (entry.generation() != connection.outGeneration.get()) {
                        continue;
                    }
                    WebSocketSession session = connection.clientSession;
                    if (!session.isOpen()) {
                        return;
                    }
                    try {
                        session.sendMessage(new BinaryMessage(entry.audio()));
                    } catch (Exception ex) {
                        log.warn(
                            "Failed to send voice audio frame sessionId={} error={}",
                            connection.sessionId,
                            ex.getClass().getSimpleName()
                        );
                        sendFailed = true;
                    }
                }
                if (sendFailed) {
                    finalizeCancelled(connection);
                    return;
                }
            } else {
                sendControl(connection, entry.control());
            }
        }
    }

    private void finalizeCancelled(VoiceConnection connection) {
        if (!connection.finalized.compareAndSet(false, true)) {
            return;
        }
        try {
            stopUpstream(connection, false);
            persist(connection, "CANCELLED");
        } catch (RuntimeException ex) {
            log.error(
                "Failed to finalize cancelled voice session sessionId={} error={}",
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
        } finally {
            cleanup(connection);
        }
    }

    private void audioStreamEnd(VoiceConnection connection) {
        if (connection.finalized.get() || connection.upstream == null) {
            return;
        }
        connection.upstreamQueue.offerControl(AUDIO_STREAM_END_JSON);
    }

    private void modeSwitch(VoiceConnection connection, JsonNode message) {
        JsonNode modeNode = message.get("mode");
        if (modeNode == null || !modeNode.isString()) {
            log.warn("Ignoring mode_switch without string mode sessionId={}", connection.sessionId);
            return;
        }
        VoiceMode target;
        if ("ACTOR".equals(modeNode.asString())) {
            target = VoiceMode.ACTOR;
        } else if ("COACH".equals(modeNode.asString())) {
            target = VoiceMode.COACH;
        } else {
            log.warn("Ignoring mode_switch with unknown mode sessionId={}", connection.sessionId);
            return;
        }
        LiveUpstream upstream = connection.upstream;
        if (upstream == null || connection.finalized.get()) {
            return;
        }
        String instruction = systemInstruction(connection, target);
        String payload;
        try {
            payload = contextUpdateJson(instruction);
        } catch (RuntimeException ex) {
            log.warn("Failed to serialize voice contextUpdate sessionId={}", connection.sessionId);
            return;
        }
        long seq = connection.modeRequestSeq.incrementAndGet();
        CompletableFuture<Void> send;
        try {
            send = upstream.sendText(payload);
        } catch (RuntimeException ex) {
            log.warn(
                "Voice contextUpdate send failed sessionId={} error={}",
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
            handleActiveUpstreamBroken(connection, upstream);
            return;
        }
        send.whenComplete((ignored, error) -> {
            if (error != null) {
                if (!connection.finalized.get()) {
                    log.warn(
                        "Voice contextUpdate send failed sessionId={} error={}",
                        connection.sessionId,
                        error.getClass().getSimpleName()
                    );
                    handleActiveUpstreamBroken(connection, upstream);
                }
                return;
            }
            if (connection.finalized.get()) {
                return;
            }
            synchronized (connection.modeLock) {
                if (connection.modeRequestSeq.get() != seq) {
                    return;
                }
                connection.mode = target;
            }
            sendModeSwitch(connection, target);
            sendStatus(connection, target == VoiceMode.COACH ? "coach" : "live");
            log.info("Voice mode switched sessionId={} mode={}", connection.sessionId, target);
        });
    }

    /** Builds the system instruction for a mode, appending accumulated lore only for ACTOR. */
    private String systemInstruction(VoiceConnection connection, VoiceMode target) {
        String prompt = prompts.text(target == VoiceMode.COACH
            ? PromptRegistry.COACH_PAUSE_V1
            : PromptRegistry.LIVE_SCENE_V1);
        String base = contextAssembler
            .assemble(connection.ownerId, connection.campaignId, connection.characterId, prompt)
            .text();
        if (target == VoiceMode.COACH) {
            return base;
        }
        String lore = connection.currentLoreContext();
        if (lore.isEmpty()) {
            return base;
        }
        return base + "\n\n" + lore;
    }

    private static String statusForMode(VoiceMode mode) {
        return mode == VoiceMode.COACH ? "coach" : "live";
    }

    private void handleResumptionUpdate(VoiceConnection connection, JsonNode update) {
        String handle = null;
        JsonNode newHandle = update.get("newHandle");
        if (newHandle != null && newHandle.isString() && !newHandle.asString().isBlank()) {
            handle = newHandle.asString();
        }
        if (handle == null) {
            JsonNode current = update.get("handle");
            if (current != null && current.isString() && !current.asString().isBlank()) {
                handle = current.asString();
            }
        }
        boolean resumable = flag(update, "resumable");
        synchronized (connection.connectLock) {
            if (handle != null) {
                connection.resumeHandle = handle;
            }
            connection.resumable = resumable;
        }
    }

    /** Proactively opens a replacement upstream (with handle when resumable) without disturbing the active one. */
    private void handleGoAway(VoiceConnection connection) {
        if (connection.finalized.get()) {
            return;
        }
        synchronized (connection.connectLock) {
            if (connection.finalized.get()
                || !connection.setupCompleteSeen
                || connection.recovering
                || connection.pendingListener != null) {
                return;
            }
            try {
                openCandidateLocked(connection);
                log.info("Voice upstream proactive reconnect started sessionId={}", connection.sessionId);
            } catch (RuntimeException ex) {
                log.warn(
                    "Voice proactive reconnect failed to start sessionId={} error={}",
                    connection.sessionId,
                    ex.getClass().getSimpleName()
                );
            }
        }
    }

    /** Assumes {@code connection.connectLock} is held so early callbacks block until the candidate is recorded. */
    private void openCandidateLocked(VoiceConnection connection) {
        String handle = reconnectHandleLocked(connection);
        LiveConnectRequest request = new LiveConnectRequest(
            liveModel,
            systemInstruction(connection, connection.mode),
            handle
        );
        UpstreamListener candidate = new UpstreamListener(connection);
        connection.pendingListener = candidate;
        try {
            LiveUpstream upstream = transport.open(request, candidate);
            candidate.upstream = upstream;
            connection.pendingUpstream = upstream;
        } catch (RuntimeException ex) {
            connection.pendingListener = null;
            connection.pendingUpstream = null;
            throw ex;
        }
    }

    private static @Nullable String reconnectHandleLocked(VoiceConnection connection) {
        if (!connection.resumable) {
            return null;
        }
        String handle = connection.resumeHandle;
        return handle == null || handle.isBlank() ? null : handle;
    }

    private void onUpstreamText(UpstreamListener source, String text) {
        VoiceConnection connection = source.connection;
        boolean dispatch = false;
        boolean committed = false;
        LiveUpstream oldUpstream = null;
        List<String> deferred = List.of();
        synchronized (connection.connectLock) {
            if (connection.finalized.get()) {
                return;
            }
            if (source == connection.listener) {
                dispatch = true;
            } else if (source == connection.pendingListener) {
                if (!isSetupCompleteMessage(text)) {
                    source.deferred.add(text);
                    return;
                }
                deferred = new ArrayList<>(source.deferred);
                source.deferred.clear();
                oldUpstream = connection.upstream;
                connection.upstream = connection.pendingUpstream;
                connection.listener = source;
                connection.pendingUpstream = null;
                connection.pendingListener = null;
                connection.recovering = false;
                connection.recoveryToken++;
                connection.reconnectAttempt = 0;
                connection.resumptions.incrementAndGet();
                connection.markSetupComplete();
                connection.connectLock.notifyAll();
                committed = true;
            } else {
                return;
            }
        }
        if (dispatch) {
            handleUpstreamText(connection, text);
            return;
        }
        if (committed) {
            if (oldUpstream != null) {
                closeUpstreamQuietly(connection, oldUpstream, false);
            }
            sendStatus(connection, statusForMode(connection.mode));
            log.info(
                "Voice upstream reconnected sessionId={} resumptions={}",
                connection.sessionId,
                connection.resumptions.get()
            );
            for (String queued : deferred) {
                handleUpstreamText(connection, queued);
            }
        }
    }

    private boolean isSetupCompleteMessage(String text) {
        try {
            JsonNode node = jsonMapper.readTree(text);
            return node != null && node.isObject() && node.has("setupComplete");
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void onUpstreamListenerBroken(UpstreamListener source) {
        VoiceConnection connection = source.connection;
        boolean initialFailure = false;
        boolean reconnecting = false;
        boolean exhaust = false;
        boolean proactiveFailure = false;
        LiveUpstream failedUpstream = source.upstream;
        synchronized (connection.connectLock) {
            if (connection.finalized.get()) {
                return;
            }
            if (source == connection.listener) {
                connection.listener = null;
                connection.upstream = null;
                connection.connectLock.notifyAll();
                if (!connection.setupCompleteSeen) {
                    initialFailure = true;
                } else {
                    beginRecoveryLocked(connection);
                    reconnecting = true;
                    exhaust = !scheduleRecoveryLocked(connection);
                }
            } else if (source == connection.pendingListener) {
                connection.pendingListener = null;
                connection.pendingUpstream = null;
                if (connection.recovering) {
                    exhaust = !scheduleRecoveryLocked(connection);
                } else {
                    proactiveFailure = true;
                }
            } else {
                return;
            }
        }
        if (proactiveFailure) {
            if (failedUpstream != null) {
                abortQuietly(connection, failedUpstream);
            }
            log.warn("Voice proactive reconnect candidate failed sessionId={}", connection.sessionId);
            return;
        }
        if (reconnecting) {
            sendStatus(connection, "reconnecting");
        }
        if (failedUpstream != null) {
            abortQuietly(connection, failedUpstream);
        }
        if (initialFailure) {
            handleUpstreamFailure(connection);
            return;
        }
        if (exhaust) {
            handleUpstreamFailure(connection);
        }
    }

    /** Marks the active socket broken from a send failure; returns false when the socket was already replaced. */
    private boolean handleActiveUpstreamBroken(VoiceConnection connection, LiveUpstream failed) {
        boolean initialFailure = false;
        boolean reconnecting = false;
        boolean exhaust = false;
        synchronized (connection.connectLock) {
            if (connection.finalized.get()) {
                return true;
            }
            if (connection.upstream != failed) {
                return false;
            }
            connection.listener = null;
            connection.upstream = null;
            connection.connectLock.notifyAll();
            if (!connection.setupCompleteSeen) {
                initialFailure = true;
            } else {
                beginRecoveryLocked(connection);
                reconnecting = true;
                exhaust = !scheduleRecoveryLocked(connection);
            }
        }
        if (reconnecting) {
            sendStatus(connection, "reconnecting");
        }
        abortQuietly(connection, failed);
        if (initialFailure || exhaust) {
            handleUpstreamFailure(connection);
        }
        return true;
    }

    /** Assumes {@code connection.connectLock} is held. */
    private void beginRecoveryLocked(VoiceConnection connection) {
        connection.recovering = true;
        connection.recoveryToken++;
        connection.reconnectAttempt = 0;
        UpstreamListener pending = connection.pendingListener;
        LiveUpstream pendingUpstream = connection.pendingUpstream;
        connection.pendingListener = null;
        connection.pendingUpstream = null;
        if (pending != null) {
            pending.deferred.clear();
        }
        if (pendingUpstream != null) {
            abortQuietly(connection, pendingUpstream);
        }
    }

    /** Assumes {@code connection.connectLock} is held; returns false when the retry budget is exhausted. */
    private boolean scheduleRecoveryLocked(VoiceConnection connection) {
        if (!connection.recovering || connection.reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            return false;
        }
        connection.reconnectAttempt++;
        int attempt = connection.reconnectAttempt;
        long token = connection.recoveryToken;
        long delayMs = RECONNECT_BACKOFF_MS[attempt - 1];
        CompletableFuture.delayedExecutor(delayMs, TimeUnit.MILLISECONDS)
            .execute(() -> runRecoveryAttempt(connection, token, attempt));
        return true;
    }

    private void runRecoveryAttempt(VoiceConnection connection, long token, int attempt) {
        boolean exhaust = false;
        synchronized (connection.connectLock) {
            if (connection.finalized.get()
                || !connection.recovering
                || connection.recoveryToken != token
                || connection.reconnectAttempt != attempt
                || connection.pendingListener != null
                || connection.listener != null
                || connection.upstream != null) {
                return;
            }
            try {
                openCandidateLocked(connection);
                log.info(
                    "Voice reconnect attempt started sessionId={} attempt={}",
                    connection.sessionId,
                    attempt
                );
                return;
            } catch (RuntimeException ex) {
                log.warn(
                    "Voice reconnect attempt failed to start sessionId={} attempt={} error={}",
                    connection.sessionId,
                    attempt,
                    ex.getClass().getSimpleName()
                );
                exhaust = !scheduleRecoveryLocked(connection);
            }
        }
        if (exhaust) {
            handleUpstreamFailure(connection);
        }
    }

    private void abortQuietly(VoiceConnection connection, LiveUpstream upstream) {
        closeUpstreamQuietly(connection, upstream, true);
    }

    private void closeUpstreamQuietly(VoiceConnection connection, LiveUpstream upstream, boolean abort) {
        try {
            if (abort) {
                upstream.abort();
            } else {
                upstream.close();
            }
        } catch (RuntimeException ex) {
            log.warn(
                "Failed to stop Gemini Live upstream sessionId={} error={}",
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
        }
    }

    private String contextUpdateJson(String instruction) {
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("text", instruction);
        Map<String, Object> systemInstruction = new LinkedHashMap<>();
        systemInstruction.put("parts", List.of(part));
        Map<String, Object> contextUpdate = new LinkedHashMap<>();
        contextUpdate.put("systemInstruction", systemInstruction);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("contextUpdate", contextUpdate);
        return jsonMapper.writeValueAsString(root);
    }

    private void handleToolCall(VoiceConnection connection, JsonNode toolCall) {
        if (connection.finalized.get()) {
            return;
        }
        JsonNode functionCalls = toolCall.get("functionCalls");
        if (functionCalls == null || !functionCalls.isArray()) {
            return;
        }
        for (JsonNode functionCall : functionCalls) {
            if (functionCall == null || !functionCall.isObject()) {
                continue;
            }
            JsonNode nameNode = functionCall.get("name");
            String name = nameNode != null && nameNode.isString() ? nameNode.asString() : "";
            if (!"lookup_lore".equals(name)) {
                log.warn("Ignoring unsupported voice tool call sessionId={}", connection.sessionId);
                continue;
            }
            JsonNode idNode = functionCall.get("id");
            String callId = idNode != null && idNode.isString() && !idNode.asString().isBlank()
                ? idNode.asString()
                : syntheticCallId(connection);
            JsonNode args = functionCall.get("args");
            String query = "";
            if (args != null && args.isObject()) {
                JsonNode queryNode = args.get("query");
                if (queryNode != null && queryNode.isString()) {
                    query = queryNode.asString().strip();
                }
            }
            LoreCall call = new LoreCall(callId, query);
            connection.loreCalls.put(callId, call);
            Thread.ofVirtual()
                .name("voice-lore-" + connection.sessionId)
                .start(() -> runLoreLookup(connection, call));
        }
    }

    private static String syntheticCallId(VoiceConnection connection) {
        String candidate;
        do {
            candidate = "call-" + UUID.randomUUID();
        } while (connection.loreCalls.containsKey(candidate));
        return candidate;
    }

    private void handleToolCallCancellation(VoiceConnection connection, JsonNode cancellation) {
        JsonNode ids = cancellation.get("ids");
        if (ids == null || !ids.isArray()) {
            return;
        }
        for (JsonNode idNode : ids) {
            if (idNode == null || !idNode.isString()) {
                continue;
            }
            LoreCall call = connection.loreCalls.get(idNode.asString());
            if (call == null) {
                continue;
            }
            synchronized (call) {
                if (!call.responded) {
                    call.cancelled = true;
                }
            }
        }
    }

    private void runLoreLookup(VoiceConnection connection, LoreCall call) {
        try {
            long startNanos = System.nanoTime();
            List<LoreSearchPort.Candidate> top = List.of();
            boolean error;
            if (call.query.isEmpty()) {
                log.warn("Ignoring lookup_lore with blank query sessionId={} callId={}",
                    connection.sessionId, call.id);
                error = true;
            } else {
                try {
                    top = searchLore(connection, call.query);
                    error = false;
                } catch (RuntimeException ex) {
                    log.warn(
                        "Voice lookup_lore failed sessionId={} callId={} error={}",
                        connection.sessionId,
                        call.id,
                        ex.getClass().getSimpleName()
                    );
                    error = true;
                }
            }
            int latencyMs = elapsedMillis(startNanos);
            synchronized (call) {
                if (call.cancelled || connection.finalized.get()) {
                    recordLoreLedger(connection, latencyMs, "CANCELLED");
                    return;
                }
                call.responded = true;
            }
            String output = error ? ABSENCE_TEXT : snippets(top);
            String toolResponse = toolResponseJson(call.id, output);
            if (!sendUpstream(connection, toolResponse, "toolResponse")) {
                recordLoreLedger(connection, latencyMs, "ERROR");
                return;
            }
            if (!error) {
                connection.addLore(top);
                if (connection.mode == VoiceMode.ACTOR) {
                    String contextUpdate = contextUpdateJson(systemInstruction(connection, VoiceMode.ACTOR));
                    if (!sendUpstream(connection, contextUpdate, "contextUpdate")) {
                        recordLoreLedger(connection, latencyMs, "ERROR");
                        return;
                    }
                }
            }
            recordLoreLedger(connection, latencyMs, error ? "ERROR" : "SUCCESS");
        } finally {
            connection.loreCalls.remove(call.id, call);
        }
    }

    private List<LoreSearchPort.Candidate> searchLore(VoiceConnection connection, String query) {
        LoreSearchPort.Candidates candidates = loreSearch.candidates(
            connection.ownerId,
            connection.campaignId,
            new LoreSearchPort.Query(query, null, null, LoreSearchService.MIN_PER_BRANCH),
            null
        );
        return LoreSearchService.rankCandidates(candidates).stream()
            .limit(LORE_RESULT_LIMIT)
            .map(LoreSearchService.RankedCandidate::candidate)
            .toList();
    }

    private static String snippets(List<LoreSearchPort.Candidate> candidates) {
        if (candidates.isEmpty()) {
            return ABSENCE_TEXT;
        }
        List<String> lines = new ArrayList<>(candidates.size());
        for (LoreSearchPort.Candidate candidate : candidates) {
            String snippet = candidate.snippet() == null ? "" : candidate.snippet().strip();
            lines.add(snippet.isEmpty() ? candidate.title() : candidate.title() + ": " + snippet);
        }
        return String.join("\n", lines);
    }

    private String toolResponseJson(String callId, String output) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("output", output);
        Map<String, Object> functionResponse = new LinkedHashMap<>();
        functionResponse.put("id", callId);
        functionResponse.put("name", "lookup_lore");
        functionResponse.put("response", response);
        Map<String, Object> toolResponse = new LinkedHashMap<>();
        toolResponse.put("functionResponses", List.of(functionResponse));
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("toolResponse", toolResponse);
        return jsonMapper.writeValueAsString(root);
    }

    private boolean sendUpstream(VoiceConnection connection, String payload, String kind) {
        LiveUpstream upstream = connection.upstream;
        if (upstream == null || connection.finalized.get()) {
            return false;
        }
        try {
            upstream.sendText(payload).get(SEND_WAIT_SECONDS, TimeUnit.SECONDS);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException | RuntimeException ex) {
            log.warn(
                "Voice {} send failed sessionId={} error={}",
                kind,
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
            if (!connection.finalized.get()) {
                handleActiveUpstreamBroken(connection, upstream);
            }
            return false;
        }
    }

    private void recordLoreLedger(VoiceConnection connection, int latencyMs, String status) {
        try {
            ledger.recordVoiceLoreLookup(
                connection.ownerId,
                connection.sessionId,
                liveModel,
                PromptRegistry.LIVE_SCENE_V1,
                latencyMs,
                status,
                connection.characterId
            );
        } catch (RuntimeException ex) {
            log.warn(
                "Voice lore ledger write failed sessionId={} error={}",
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
        }
    }

    private static int elapsedMillis(long startNanos) {
        long millis = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
        return (int) Math.min(Integer.MAX_VALUE, millis);
    }

    private void sendModeSwitch(VoiceConnection connection, VoiceMode mode) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "mode_switch");
        payload.put("mode", mode.name());
        try {
            sendControl(connection, jsonMapper.writeValueAsString(payload));
        } catch (RuntimeException ex) {
            log.warn("Failed to serialize mode_switch sessionId={}", connection.sessionId);
        }
    }

    private void endScene(VoiceConnection connection) {
        if (!connection.finalized.compareAndSet(false, true)) {
            return;
        }
        try {
            stopUpstream(connection, true);
            List<TranscriptTurnInput> turns = connection.transcriptSnapshot();
            boolean skippedAnalysis = turns.isEmpty();
            PrepSessionStatus emptyStatus = connection.targetStatusOnClose();
            int latencyMs = connection.latencyMillis();
            int inputTokens = connection.promptTokens.get();
            int outputTokens = connection.responseTokens.get();
            int resumptions = connection.resumptions.get();
            BigDecimal audioSeconds = audioSeconds(connection.bytesSentUpstream.get());
            transactions.executeWithoutResult(status -> {
                prep.finishVoiceScene(
                    connection.ownerId,
                    connection.campaignId,
                    connection.characterId,
                    connection.sessionId,
                    turns,
                    emptyStatus
                );
                ledger.recordLiveScene(
                    connection.ownerId,
                    connection.sessionId,
                    liveModel,
                    PromptRegistry.LIVE_SCENE_V1,
                    inputTokens,
                    outputTokens,
                    audioSeconds,
                    latencyMs,
                    "SUCCESS",
                    connection.characterId,
                    resumptions,
                    skippedAnalysis
                );
            });
            closeClient(connection, CloseStatus.NORMAL.getCode(), "scene ended");
            log.info(
                "Voice scene ended sessionId={} skippedAnalysis={} inputTokens={} outputTokens={} audioSeconds={}",
                connection.sessionId,
                skippedAnalysis,
                inputTokens,
                outputTokens,
                audioSeconds
            );
        } catch (RuntimeException ex) {
            log.error(
                "Failed to end voice scene sessionId={} error={}",
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
            closeClient(connection, CLOSE_INTERNAL_ERROR, "end scene failed");
        } finally {
            cleanup(connection);
        }
    }

    private void protocolViolation(VoiceConnection connection) {
        if (!connection.finalized.compareAndSet(false, true)) {
            return;
        }
        try {
            stopUpstream(connection, true);
            closeClient(connection, CLOSE_POLICY_VIOLATION, "invalid binary frame");
            persist(connection, "CANCELLED");
        } catch (RuntimeException ex) {
            log.error(
                "Failed to handle voice protocol violation sessionId={} error={}",
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
        } finally {
            cleanup(connection);
        }
    }

    private void handleUpstreamFailure(VoiceConnection connection) {
        if (!connection.finalized.compareAndSet(false, true)) {
            return;
        }
        try {
            stopUpstream(connection, true);
            sendStatus(connection, "error");
            closeClient(connection, CLOSE_INTERNAL_ERROR, "upstream error");
            persist(connection, "ERROR");
        } catch (RuntimeException ex) {
            log.error(
                "Failed to handle voice upstream failure sessionId={} error={}",
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
        } finally {
            cleanup(connection);
        }
    }

    private void persist(VoiceConnection connection, String ledgerStatus) {
        int latencyMs = connection.latencyMillis();
        int inputTokens = connection.promptTokens.get();
        int outputTokens = connection.responseTokens.get();
        int resumptions = connection.resumptions.get();
        PrepSessionStatus targetStatus = connection.targetStatusOnClose();
        List<TranscriptTurnInput> turns = connection.transcriptSnapshot();
        BigDecimal audioSeconds = audioSeconds(connection.bytesSentUpstream.get());
        transactions.executeWithoutResult(status -> {
            prep.saveVoiceSceneTranscript(
                connection.ownerId,
                connection.campaignId,
                connection.characterId,
                connection.sessionId,
                turns,
                targetStatus
            );
            ledger.recordLiveScene(
                connection.ownerId,
                connection.sessionId,
                liveModel,
                PromptRegistry.LIVE_SCENE_V1,
                inputTokens,
                outputTokens,
                audioSeconds,
                latencyMs,
                ledgerStatus,
                connection.characterId,
                resumptions,
                true
            );
        });
        log.info(
            "Voice session closed sessionId={} status={} latencyMs={} inputTokens={} outputTokens={} audioSeconds={}",
            connection.sessionId,
            ledgerStatus,
            latencyMs,
            inputTokens,
            outputTokens,
            audioSeconds
        );
    }

    private static BigDecimal audioSeconds(long bytesSentUpstream) {
        long bytes = Math.max(0L, bytesSentUpstream);
        return BigDecimal.valueOf(bytes)
            .divide(BigDecimal.valueOf(32000L), 2, RoundingMode.HALF_UP);
    }

    private void handleUpstreamText(VoiceConnection connection, String text) {
        if (connection.finalized.get()) {
            return;
        }
        JsonNode message;
        try {
            message = jsonMapper.readTree(text);
        } catch (RuntimeException ex) {
            log.warn("Ignoring malformed Gemini Live message sessionId={}", connection.sessionId);
            return;
        }
        if (message == null || !message.isObject()) {
            return;
        }
        JsonNode usage = message.get("usageMetadata");
        if (usage != null && usage.isObject()) {
            connection.promptTokens.set(Math.max(0, usage.path("promptTokenCount").asInt(0)));
            connection.responseTokens.set(Math.max(0, usage.path("responseTokenCount").asInt(0)));
        }
        if (message.has("setupComplete") && !connection.finalized.get()) {
            connection.markSetupComplete();
            sendStatus(connection, statusForMode(connection.mode));
            log.info(
                "Voice session live sessionId={} latencyMs={}",
                connection.sessionId,
                connection.latencyMillis()
            );
        }
        JsonNode resumptionUpdate = message.get("sessionResumptionUpdate");
        if (resumptionUpdate != null && resumptionUpdate.isObject()) {
            handleResumptionUpdate(connection, resumptionUpdate);
        }
        JsonNode goAway = message.get("goAway");
        if (goAway != null && goAway.isObject()) {
            handleGoAway(connection);
        }
        JsonNode serverContent = message.get("serverContent");
        if (serverContent != null && serverContent.isObject()) {
            handleServerContent(connection, serverContent);
        }
        JsonNode toolCall = message.get("toolCall");
        if (toolCall != null && toolCall.isObject()) {
            handleToolCall(connection, toolCall);
        }
        JsonNode cancellation = message.get("toolCallCancellation");
        if (cancellation != null && cancellation.isObject()) {
            handleToolCallCancellation(connection, cancellation);
        }
    }

    private void handleServerContent(VoiceConnection connection, JsonNode serverContent) {
        if (flag(serverContent, "interrupted")) {
            handleInterrupted(connection);
        }
        JsonNode modelTurn = serverContent.get("modelTurn");
        if (modelTurn != null && modelTurn.isObject()) {
            handleModelTurn(connection, modelTurn);
        }
        JsonNode inputTranscription = serverContent.get("inputTranscription");
        if (inputTranscription != null && inputTranscription.isObject()) {
            handleTranscriptionNode(connection, TranscriptTurnRole.PLAYER, inputTranscription);
        }
        JsonNode outputTranscription = serverContent.get("outputTranscription");
        if (outputTranscription != null && outputTranscription.isObject()) {
            handleTranscriptionNode(connection, TranscriptTurnRole.DIRECTOR, outputTranscription);
        }
        if (flag(serverContent, "turnComplete")) {
            connection.finalizeCurrentTurn();
        }
    }

    private void handleModelTurn(VoiceConnection connection, JsonNode modelTurn) {
        JsonNode parts = modelTurn.get("parts");
        if (parts == null || !parts.isArray()) {
            return;
        }
        for (JsonNode part : parts) {
            if (part == null || !part.isObject()) {
                continue;
            }
            JsonNode inlineData = part.get("inlineData");
            if (inlineData == null || !inlineData.isObject()) {
                continue;
            }
            JsonNode dataNode = inlineData.get("data");
            if (dataNode == null || !dataNode.isString()) {
                continue;
            }
            String encoded = dataNode.asString();
            if (encoded.isEmpty()) {
                continue;
            }
            byte[] pcm;
            try {
                pcm = Base64.getDecoder().decode(encoded);
            } catch (IllegalArgumentException ex) {
                log.warn("Ignoring malformed Gemini audio chunk sessionId={}", connection.sessionId);
                continue;
            }
            enqueueDownstreamAudio(connection, pcm);
        }
    }

    private void enqueueDownstreamAudio(VoiceConnection connection, byte[] pcm) {
        if (pcm.length == 0 || connection.finalized.get()) {
            return;
        }
        connection.downstreamCarry.write(pcm, 0, pcm.length);
        byte[] all = connection.downstreamCarry.toByteArray();
        int frames = all.length / DOWNSTREAM_FRAME_BYTES;
        if (frames == 0) {
            return;
        }
        long generation = connection.outGeneration.get();
        for (int i = 0; i < frames; i++) {
            int from = i * DOWNSTREAM_FRAME_BYTES;
            byte[] frame = Arrays.copyOfRange(all, from, from + DOWNSTREAM_FRAME_BYTES);
            connection.outgoingQueue.offerAudio(frame, generation);
        }
        int consumed = frames * DOWNSTREAM_FRAME_BYTES;
        connection.downstreamCarry.reset();
        int remaining = all.length - consumed;
        if (remaining > 0) {
            connection.downstreamCarry.write(all, consumed, remaining);
        }
    }

    private void handleTranscriptionNode(
        VoiceConnection connection,
        TranscriptTurnRole role,
        JsonNode transcription
    ) {
        JsonNode textNode = transcription.get("text");
        String text = textNode != null && textNode.isString() ? textNode.asString() : null;
        boolean finished = flag(transcription, "finished");
        handleTranscription(connection, role, text, finished);
    }

    private void handleTranscription(
        VoiceConnection connection,
        TranscriptTurnRole role,
        @Nullable String text,
        boolean finished
    ) {
        if (connection.finalized.get()) {
            return;
        }
        synchronized (connection.transcriptLock) {
            if (connection.currentRole != null && connection.currentRole != role) {
                connection.finalizeCurrentTurnLocked();
            }
            if (connection.currentRole == null) {
                connection.currentRole = role;
            }
            if (text != null) {
                connection.currentText.append(text);
            }
            if (finished) {
                connection.finalizeCurrentTurnLocked();
            }
        }
        if (text != null && !text.isBlank()) {
            emitTranscriptDelta(connection, role, text, finished);
        }
    }

    private void emitTranscriptDelta(
        VoiceConnection connection,
        TranscriptTurnRole role,
        String text,
        boolean finished
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "transcript_delta");
        payload.put("role", role.name());
        payload.put("text", text);
        payload.put("final", finished);
        try {
            sendControl(connection, jsonMapper.writeValueAsString(payload));
        } catch (RuntimeException ex) {
            log.warn("Failed to serialize transcript_delta sessionId={}", connection.sessionId);
        }
    }

    private void handleInterrupted(VoiceConnection connection) {
        connection.finalizeCurrentTurn();
        synchronized (connection.sendLock) {
            connection.outGeneration.incrementAndGet();
            connection.outgoingQueue.clearAudio();
            connection.downstreamCarry.reset();
            sendTextLocked(connection, BARGE_IN_JSON);
        }
    }

    private String realtimeInputJson(byte[] frame) {
        Map<String, Object> audio = new LinkedHashMap<>();
        audio.put("mimeType", UPSTREAM_AUDIO_MIME);
        audio.put("data", Base64.getEncoder().encodeToString(frame));
        Map<String, Object> realtimeInput = new LinkedHashMap<>();
        realtimeInput.put("audio", audio);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("realtimeInput", realtimeInput);
        return jsonMapper.writeValueAsString(root);
    }

    private static boolean flag(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isBoolean() && value.asBoolean();
    }

    private void stopUpstream(VoiceConnection connection, boolean abort) {
        LiveUpstream active;
        LiveUpstream pending;
        synchronized (connection.connectLock) {
            connection.recoveryToken++;
            connection.recovering = false;
            connection.reconnectAttempt = 0;
            active = connection.upstream;
            pending = connection.pendingUpstream;
            connection.upstream = null;
            connection.pendingUpstream = null;
            connection.pendingListener = null;
            connection.listener = null;
            connection.connectLock.notifyAll();
        }
        if (active != null) {
            closeUpstreamQuietly(connection, active, abort);
        }
        if (pending != null) {
            closeUpstreamQuietly(connection, pending, abort);
        }
    }

    private void cleanup(VoiceConnection connection) {
        connections.remove(connection.sessionId, connection);
        synchronized (connection.connectLock) {
            connection.recoveryToken++;
            connection.recovering = false;
            connection.connectLock.notifyAll();
        }
        connection.upstreamQueue.close();
        connection.outgoingQueue.close();
        Thread upstreamPump = connection.upstreamPump;
        if (upstreamPump != null) {
            upstreamPump.interrupt();
        }
        Thread downstreamPump = connection.downstreamPump;
        if (downstreamPump != null) {
            downstreamPump.interrupt();
        }
        registry.release(connection.sessionId, connection.ownerId);
    }

    private void sendStatus(VoiceConnection connection, String state) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "session_status");
        payload.put("state", state);
        try {
            sendControl(connection, jsonMapper.writeValueAsString(payload));
        } catch (RuntimeException ex) {
            log.warn("Failed to serialize session_status sessionId={}", connection.sessionId);
        }
    }

    private void sendControl(VoiceConnection connection, String payload) {
        synchronized (connection.sendLock) {
            sendTextLocked(connection, payload);
        }
    }

    private boolean sendTextLocked(VoiceConnection connection, String payload) {
        WebSocketSession session = connection.clientSession;
        if (!session.isOpen()) {
            return false;
        }
        try {
            session.sendMessage(new TextMessage(payload));
            return true;
        } catch (Exception ex) {
            log.warn(
                "Failed to send voice control event sessionId={} error={}",
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
            return false;
        }
    }

    private void closeClient(VoiceConnection connection, int code, String reason) {
        WebSocketSession session = connection.clientSession;
        try {
            if (session.isOpen()) {
                session.close(new CloseStatus(code, reason));
            }
        } catch (Exception ex) {
            log.warn(
                "Failed to close voice WebSocket sessionId={} error={}",
                connection.sessionId,
                ex.getClass().getSimpleName()
            );
        }
    }

    private static UUID uuid(Object value) {
        return value instanceof UUID uuid ? uuid : null;
    }

    private final class UpstreamListener implements LiveListener {

        private final VoiceConnection connection;
        private final List<String> deferred = new ArrayList<>();
        private volatile LiveUpstream upstream;

        private UpstreamListener(VoiceConnection connection) {
            this.connection = connection;
        }

        @Override
        public void onOpen() {
            // Setup is sent by the transport as soon as the upstream socket opens.
        }

        @Override
        public void onText(String text) {
            onUpstreamText(this, text);
        }

        @Override
        public void onClose(int statusCode, String reason) {
            onUpstreamListenerBroken(this);
        }

        @Override
        public void onError(Throwable error) {
            onUpstreamListenerBroken(this);
        }
    }

    private enum VoiceMode {
        ACTOR,
        COACH
    }

    private static final class LoreCall {

        private final String id;
        private final String query;
        private boolean cancelled;
        private boolean responded;

        private LoreCall(String id, String query) {
            this.id = id;
            this.query = query;
        }
    }

    private static final class VoiceConnection {

        private final WebSocketSession clientSession;
        private final UUID ownerId;
        private final UUID sessionId;
        private final UUID campaignId;
        private final UUID characterId;
        private final long connectStartedNanos;
        private final Object sendLock = new Object();
        private final Object modeLock = new Object();
        private final Object transcriptLock = new Object();
        private final Object loreLock = new Object();
        private final ConcurrentHashMap<String, LoreCall> loreCalls = new ConcurrentHashMap<>();
        private final LinkedHashMap<UUID, String> loreNotes = new LinkedHashMap<>();
        private final AtomicInteger promptTokens = new AtomicInteger();
        private final AtomicInteger responseTokens = new AtomicInteger();
        private final AtomicLong bytesSentUpstream = new AtomicLong();
        private final AtomicLong outGeneration = new AtomicLong();
        private final AtomicLong modeRequestSeq = new AtomicLong();
        private final AtomicBoolean finalized = new AtomicBoolean();
        private final VoiceAudioQueue upstreamQueue = new VoiceAudioQueue();
        private final VoiceAudioQueue outgoingQueue = new VoiceAudioQueue();
        private final ByteArrayOutputStream downstreamCarry = new ByteArrayOutputStream();
        private final List<TranscriptTurnInput> turns = new ArrayList<>();
        private TranscriptTurnRole currentRole;
        private final StringBuilder currentText = new StringBuilder();
        private boolean turnLimitWarned;
        private final Object connectLock = new Object();
        private volatile LiveUpstream upstream;
        private volatile UpstreamListener listener;
        private volatile LiveUpstream pendingUpstream;
        private volatile UpstreamListener pendingListener;
        private volatile boolean setupCompleteSeen;
        private volatile String resumeHandle;
        private volatile boolean resumable;
        private volatile boolean recovering;
        private long recoveryToken;
        private int reconnectAttempt;
        private volatile long setupCompleteNanos = -1L;
        private volatile VoiceMode mode = VoiceMode.ACTOR;
        private volatile String loreContext = "";
        private final AtomicInteger resumptions = new AtomicInteger();
        private volatile Thread upstreamPump;
        private volatile Thread downstreamPump;

        private VoiceConnection(
            WebSocketSession clientSession,
            UUID ownerId,
            UUID sessionId,
            UUID campaignId,
            UUID characterId,
            long connectStartedNanos
        ) {
            this.clientSession = clientSession;
            this.ownerId = ownerId;
            this.sessionId = sessionId;
            this.campaignId = campaignId;
            this.characterId = characterId;
            this.connectStartedNanos = connectStartedNanos;
        }

        private void markSetupComplete() {
            setupCompleteSeen = true;
            if (setupCompleteNanos < 0) {
                setupCompleteNanos = Math.max(0L, System.nanoTime() - connectStartedNanos);
            }
        }

        private void finalizeCurrentTurn() {
            synchronized (transcriptLock) {
                finalizeCurrentTurnLocked();
            }
        }

        private void finalizeCurrentTurnLocked() {
            TranscriptTurnRole role = currentRole;
            if (role == null) {
                return;
            }
            String raw = currentText.toString();
            currentRole = null;
            currentText.setLength(0);
            String content = raw.strip();
            if (content.isEmpty()) {
                return;
            }
            if (content.length() > MAX_TURN_CHARS) {
                content = content.substring(0, MAX_TURN_CHARS);
                warnTurnLimits();
            }
            if (turns.size() >= MAX_TRANSCRIPT_TURNS) {
                warnTurnLimits();
                return;
            }
            turns.add(new TranscriptTurnInput(role, content));
        }

        private void warnTurnLimits() {
            if (!turnLimitWarned) {
                turnLimitWarned = true;
                log.warn(
                    "Voice transcript hit size limits sessionId={} maxTurns={} maxTurnChars={}",
                    sessionId,
                    MAX_TRANSCRIPT_TURNS,
                    MAX_TURN_CHARS
                );
            }
        }

        private List<TranscriptTurnInput> transcriptSnapshot() {
            synchronized (transcriptLock) {
                finalizeCurrentTurnLocked();
                return List.copyOf(turns);
            }
        }

        private int latencyMillis() {
            long elapsed = setupCompleteNanos >= 0
                ? setupCompleteNanos
                : Math.max(0L, System.nanoTime() - connectStartedNanos);
            long millis = elapsed / 1_000_000L;
            return (int) Math.min(Integer.MAX_VALUE, millis);
        }

        private PrepSessionStatus targetStatusOnClose() {
            return mode == VoiceMode.COACH ? PrepSessionStatus.PAUSED : PrepSessionStatus.ACTIVE;
        }

        /** Accumulated lookup_lore block for the live scene; populated by the tool handler. */
        private String currentLoreContext() {
            return loreContext;
        }

        /** Adds new lore notes (deduplicated by entryId) while keeping the block within budget. */
        private void addLore(List<LoreSearchPort.Candidate> candidates) {
            synchronized (loreLock) {
                StringBuilder block = new StringBuilder(loreContext);
                for (LoreSearchPort.Candidate candidate : candidates) {
                    if (loreNotes.containsKey(candidate.entryId())) {
                        continue;
                    }
                    String snippet = candidate.snippet() == null ? "" : candidate.snippet().strip();
                    String note = snippet.isEmpty()
                        ? "### Lore: " + candidate.title()
                        : "### Lore: " + candidate.title() + "\n" + snippet;
                    int separator = block.length() == 0 ? 0 : 2;
                    int remaining = LORE_BLOCK_MAX_CHARS - block.length() - separator;
                    if (remaining <= 0) {
                        continue;
                    }
                    if (note.length() > remaining) {
                        if (remaining == 1) {
                            continue;
                        }
                        note = note.substring(0, remaining - 1) + "…";
                    }
                    if (separator > 0) {
                        block.append("\n\n");
                    }
                    block.append(note);
                    loreNotes.put(candidate.entryId(), note);
                }
                loreContext = block.toString();
            }
        }
    }
}
