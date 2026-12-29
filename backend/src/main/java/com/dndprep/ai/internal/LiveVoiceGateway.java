package com.dndprep.ai.internal;

import com.dndprep.ai.internal.GeminiLiveTransport.LiveConnectRequest;
import com.dndprep.ai.internal.GeminiLiveTransport.LiveListener;
import com.dndprep.ai.internal.GeminiLiveTransport.LiveUpstream;
import com.dndprep.prep.PrepSessionCommand;
import com.dndprep.prep.PrepSessionStatus;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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

    private final GeminiLiveTransport transport;
    private final TextGenerationGateway textGateway;
    private final PrepSessionCommand prep;
    private final ContextAssembler contextAssembler;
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
            LiveUpstream upstream = transport.open(
                new LiveConnectRequest(liveModel, instruction, null),
                new UpstreamListener(connection)
            );
            connection.attachUpstream(upstream);
            log.info("Voice session connecting sessionId={} ownerId={}", sessionId, ownerId);
        } catch (RuntimeException ex) {
            log.warn("Voice upstream start failed sessionId={} error={}", sessionId, ex.getClass().getSimpleName());
            handleUpstreamFailure(connection);
        }
    }

    void onClientClosed(WebSocketSession session) {
        UUID sessionId = uuid(session.getAttributes().get(VoiceHandshakeInterceptor.ATTR_SESSION_ID));
        if (sessionId == null) {
            return;
        }
        VoiceConnection connection = connections.get(sessionId);
        if (connection == null || connection.clientSession != session) {
            return;
        }
        finalizeCancelled(connection);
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
        int resumptions = connection.resumptions;
        PrepSessionStatus targetStatus = connection.targetStatusOnClose();
        transactions.executeWithoutResult(status -> {
            prep.saveVoiceSceneTranscript(
                connection.ownerId,
                connection.campaignId,
                connection.characterId,
                connection.sessionId,
                List.of(),
                targetStatus
            );
            ledger.recordLiveScene(
                connection.ownerId,
                connection.sessionId,
                liveModel,
                PromptRegistry.LIVE_SCENE_V1,
                inputTokens,
                outputTokens,
                BigDecimal.ZERO,
                latencyMs,
                ledgerStatus,
                connection.characterId,
                resumptions,
                true
            );
        });
        log.info(
            "Voice session closed sessionId={} status={} latencyMs={} inputTokens={} outputTokens={}",
            connection.sessionId,
            ledgerStatus,
            latencyMs,
            inputTokens,
            outputTokens
        );
    }

    private void handleUpstreamText(VoiceConnection connection, String text) {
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
            sendStatus(connection, "live");
            log.info(
                "Voice session live sessionId={} latencyMs={}",
                connection.sessionId,
                connection.latencyMillis()
            );
        }
    }

    private void stopUpstream(VoiceConnection connection, boolean abort) {
        LiveUpstream upstream = connection.upstream;
        if (upstream == null) {
            return;
        }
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

    private void cleanup(VoiceConnection connection) {
        connections.remove(connection.sessionId, connection);
        registry.release(connection.sessionId, connection.ownerId);
    }

    private void sendStatus(VoiceConnection connection, String state) {
        WebSocketSession session = connection.clientSession;
        if (!session.isOpen()) {
            return;
        }
        String payload;
        try {
            payload = jsonMapper.writeValueAsString(Map.of("type", "session_status", "state", state));
        } catch (RuntimeException ex) {
            log.warn("Failed to serialize session_status sessionId={}", connection.sessionId);
            return;
        }
        synchronized (session) {
            try {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(payload));
                }
            } catch (Exception ex) {
                log.warn(
                    "Failed to send session_status sessionId={} state={} error={}",
                    connection.sessionId,
                    state,
                    ex.getClass().getSimpleName()
                );
            }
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

        private UpstreamListener(VoiceConnection connection) {
            this.connection = connection;
        }

        @Override
        public void onOpen() {
            // Setup is sent by the transport as soon as the upstream socket opens.
        }

        @Override
        public void onText(String text) {
            handleUpstreamText(connection, text);
        }

        @Override
        public void onClose(int statusCode, String reason) {
            handleUpstreamFailure(connection);
        }

        @Override
        public void onError(Throwable error) {
            handleUpstreamFailure(connection);
        }
    }

    private enum VoiceMode {
        ACTOR,
        COACH
    }

    private static final class VoiceConnection {

        private final WebSocketSession clientSession;
        private final UUID ownerId;
        private final UUID sessionId;
        private final UUID campaignId;
        private final UUID characterId;
        private final long connectStartedNanos;
        private final AtomicInteger promptTokens = new AtomicInteger();
        private final AtomicInteger responseTokens = new AtomicInteger();
        private final java.util.concurrent.atomic.AtomicBoolean finalized =
            new java.util.concurrent.atomic.AtomicBoolean();
        private volatile LiveUpstream upstream;
        private volatile long setupCompleteNanos = -1L;
        private volatile VoiceMode mode = VoiceMode.ACTOR;
        private volatile int resumptions;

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

        private void attachUpstream(LiveUpstream upstream) {
            this.upstream = upstream;
            if (finalized.get()) {
                try {
                    upstream.abort();
                } catch (RuntimeException ignored) {
                    // The session already failed while the upstream was being attached.
                }
            }
        }

        private void markSetupComplete() {
            if (setupCompleteNanos < 0) {
                setupCompleteNanos = Math.max(0L, System.nanoTime() - connectStartedNanos);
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
    }
}
