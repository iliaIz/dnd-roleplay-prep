package com.dndprep.ai.internal;

import com.dndprep.prep.PrepSession;
import com.dndprep.prep.PrepSessionMode;
import com.dndprep.prep.PrepSessionQuery;
import com.dndprep.prep.PrepSessionStatus;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/** Validates ownership, voice session state and the single-active-session reservation during upgrade. */
@Component
class VoiceHandshakeInterceptor implements HandshakeInterceptor {

    static final String ATTR_OWNER_ID = "voice.ownerId";
    static final String ATTR_SESSION_ID = "voice.sessionId";
    static final String ATTR_CAMPAIGN_ID = "voice.campaignId";
    static final String ATTR_CHARACTER_ID = "voice.characterId";

    private static final Logger log = LoggerFactory.getLogger(VoiceHandshakeInterceptor.class);
    private static final String PATH_PREFIX = "/ws/voice/";

    private final PrepSessionQuery sessions;
    private final VoiceSessionRegistry registry;
    private final ThreadLocal<Reservation> pending = new ThreadLocal<>();

    VoiceHandshakeInterceptor(PrepSessionQuery sessions, VoiceSessionRegistry registry) {
        this.sessions = sessions;
        this.registry = registry;
    }

    @Override
    public boolean beforeHandshake(
        ServerHttpRequest request,
        ServerHttpResponse response,
        WebSocketHandler wsHandler,
        Map<String, Object> attributes
    ) {
        pending.remove();
        UUID ownerId = ownerId(request);
        if (ownerId == null) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        UUID sessionId = sessionId(request.getURI().getPath());
        if (sessionId == null) {
            response.setStatusCode(HttpStatus.NOT_FOUND);
            return false;
        }
        var owned = sessions.findOwnedSession(ownerId, sessionId).orElse(null);
        if (owned == null) {
            response.setStatusCode(HttpStatus.NOT_FOUND);
            return false;
        }
        PrepSession session = owned.session();
        if (session.mode() != PrepSessionMode.LIVE_SCENE
            || !PromptRegistry.LIVE_SCENE_V1.equals(session.promptVersion())
            || session.status() != PrepSessionStatus.ACTIVE) {
            response.setStatusCode(HttpStatus.CONFLICT);
            return false;
        }
        if (!registry.tryReserve(sessionId, ownerId)) {
            response.setStatusCode(HttpStatus.CONFLICT);
            return false;
        }
        pending.set(new Reservation(sessionId, ownerId));
        attributes.put(ATTR_OWNER_ID, ownerId);
        attributes.put(ATTR_SESSION_ID, sessionId);
        attributes.put(ATTR_CAMPAIGN_ID, owned.campaignId());
        attributes.put(ATTR_CHARACTER_ID, session.characterId());
        return true;
    }

    @Override
    public void afterHandshake(
        ServerHttpRequest request,
        ServerHttpResponse response,
        WebSocketHandler wsHandler,
        @Nullable Exception exception
    ) {
        Reservation reservation = pending.get();
        pending.remove();
        if (reservation != null && exception != null) {
            registry.release(reservation.sessionId(), reservation.ownerId());
            log.warn("Voice handshake failed after reservation sessionId={}", reservation.sessionId());
        }
    }

    private static @Nullable UUID ownerId(ServerHttpRequest request) {
        if (!(request.getPrincipal() instanceof Authentication authentication)
            || !authentication.isAuthenticated()
            || authentication.getName() == null) {
            return null;
        }
        try {
            return UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static @Nullable UUID sessionId(String path) {
        if (path == null || !path.startsWith(PATH_PREFIX)) {
            return null;
        }
        String raw = path.substring(PATH_PREFIX.length());
        if (raw.isEmpty() || raw.indexOf('/') >= 0) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private record Reservation(UUID sessionId, UUID ownerId) {}
}
