package com.dndprep.ai.internal;

import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

@Component
class VoiceWebSocketHandler extends AbstractWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(VoiceWebSocketHandler.class);

    private final LiveVoiceGateway gateway;

    VoiceWebSocketHandler(LiveVoiceGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Map<String, Object> attributes = session.getAttributes();
        UUID ownerId = uuid(attributes.get(VoiceHandshakeInterceptor.ATTR_OWNER_ID));
        UUID sessionId = uuid(attributes.get(VoiceHandshakeInterceptor.ATTR_SESSION_ID));
        UUID campaignId = uuid(attributes.get(VoiceHandshakeInterceptor.ATTR_CAMPAIGN_ID));
        UUID characterId = uuid(attributes.get(VoiceHandshakeInterceptor.ATTR_CHARACTER_ID));
        if (ownerId == null || sessionId == null || campaignId == null || characterId == null) {
            log.warn("Closing voice WebSocket with incomplete handshake attributes");
            closeQuietly(session, CloseStatus.SERVER_ERROR);
            return;
        }
        gateway.onConnected(session, ownerId, sessionId, campaignId, characterId);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        gateway.onClientText(session, message.getPayload());
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        byte[] payload = new byte[message.getPayload().remaining()];
        message.getPayload().get(payload);
        gateway.onClientBinary(session, payload);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("Voice WebSocket transport error sessionId={}", session.getId());
        gateway.onClientClosed(session);
        closeQuietly(session, CloseStatus.SERVER_ERROR);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        gateway.onClientClosed(session);
    }

    private static UUID uuid(Object value) {
        if (value instanceof UUID uuid) {
            return uuid;
        }
        return null;
    }

    private static void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            if (session.isOpen()) {
                session.close(status);
            }
        } catch (Exception ignored) {
            // Best effort cleanup for a failed or already closed transport.
        }
    }
}
