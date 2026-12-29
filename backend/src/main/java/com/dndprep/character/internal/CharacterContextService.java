package com.dndprep.character.internal;

import com.dndprep.character.CharacterContextQuery;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class CharacterContextService implements CharacterContextQuery {

    private final CharacterRepository characters;

    CharacterContextService(CharacterRepository characters) {
        this.characters = characters;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CharacterContext load(UUID ownerId, UUID campaignId, UUID characterId) {
        Character character = characters.get(ownerId, campaignId, characterId);
        return new CharacterContext(
            character.id(),
            character.campaignId(),
            character.name(),
            character.archetype(),
            new CoreIdentity(
                character.coreIdentity().goal(),
                character.coreIdentity().wound(),
                List.copyOf(character.coreIdentity().principles()),
                List.copyOf(character.coreIdentity().fears()),
                List.copyOf(character.coreIdentity().antiPatterns())
            ),
            new VoiceProfile(
                character.voiceProfile().pace(),
                List.copyOf(character.voiceProfile().favoritePhrases()),
                List.copyOf(character.voiceProfile().verbalTics()),
                List.copyOf(character.voiceProfile().physicalHabits())
            ),
            new SessionState(
                character.sessionState().emotionalTone(),
                List.copyOf(character.sessionState().activeHooks())
            )
        );
    }
}
