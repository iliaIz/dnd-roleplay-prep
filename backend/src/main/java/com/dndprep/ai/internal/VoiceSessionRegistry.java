package com.dndprep.ai.internal;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Atomically enforces one active voice WebSocket per session and per owner. */
@Component
class VoiceSessionRegistry {

    private final ConcurrentHashMap<UUID, UUID> bySession = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, UUID> byOwner = new ConcurrentHashMap<>();

    boolean tryReserve(UUID sessionId, UUID ownerId) {
        if (bySession.putIfAbsent(sessionId, ownerId) != null) {
            return false;
        }
        if (byOwner.putIfAbsent(ownerId, sessionId) != null) {
            bySession.remove(sessionId, ownerId);
            return false;
        }
        return true;
    }

    void release(UUID sessionId, UUID ownerId) {
        if (sessionId == null || ownerId == null) {
            return;
        }
        bySession.remove(sessionId, ownerId);
        byOwner.remove(ownerId, sessionId);
    }
}
