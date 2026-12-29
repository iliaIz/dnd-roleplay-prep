package com.dndprep.prep;

import java.util.UUID;

public interface PrepSessionQuery {

    PrepSessionPage list(UUID ownerId, UUID campaignId, UUID characterId, int page, int size);

    PrepSession get(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId);
}
