package com.dndprep.character;

import java.util.List;
import java.util.UUID;

/** Read-only character context for AI prompt assembly; ownership is verified by the implementation. */
public interface CharacterContextQuery {

    CharacterContext load(UUID ownerId, UUID campaignId, UUID characterId);

    record CharacterContext(
        UUID id,
        UUID campaignId,
        String name,
        String archetype,
        CoreIdentity coreIdentity,
        VoiceProfile voiceProfile,
        SessionState sessionState
    ) {}

    record CoreIdentity(
        String goal,
        String wound,
        List<String> principles,
        List<String> fears,
        List<String> antiPatterns
    ) {}

    record VoiceProfile(
        String pace,
        List<String> favoritePhrases,
        List<String> verbalTics,
        List<String> physicalHabits
    ) {}

    record SessionState(String emotionalTone, List<String> activeHooks) {}
}
