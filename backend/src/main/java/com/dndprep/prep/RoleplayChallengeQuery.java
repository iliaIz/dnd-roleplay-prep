package com.dndprep.prep;

import java.util.List;
import java.util.UUID;

public interface RoleplayChallengeQuery {

    List<RoleplayChallenge> activeByCharacter(UUID ownerId, UUID campaignId, UUID characterId);
}
