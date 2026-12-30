package com.dndprep.prep;

import java.util.Optional;
import java.util.UUID;

public interface PrepSessionQuery {

    PrepSessionPage list(UUID ownerId, UUID campaignId, UUID characterId, int page, int size);

    PrepSession get(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId);

    Optional<OwnedSession> findOwnedSession(UUID ownerId, UUID sessionId);

    record OwnedSession(PrepSession session, UUID campaignId) {}
}
