package com.dndprep.character.internal;

import static com.dndprep.shared.jooq.generated.campaign.tables.Campaigns.CAMPAIGNS;
import static com.dndprep.shared.jooq.generated.character.tables.Characters.CHARACTERS;
import static org.jooq.impl.DSL.currentOffsetDateTime;
import static org.jooq.impl.DSL.exists;
import static org.jooq.impl.DSL.selectOne;

import com.dndprep.shared.jooq.generated.character.tables.records.CharactersRecord;
import com.dndprep.shared.web.PreconditionFailedException;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@Repository
class CharacterRepository {

    private static final JsonMapper STORAGE = JsonMapper.builder()
        .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
        .build();

    private final DSLContext dsl;

    CharacterRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    CharacterPage list(UUID ownerId, UUID campaignId, int page, int size) {
        if (!dsl.fetchExists(CAMPAIGNS, ownedCampaign(ownerId, campaignId))) {
            throw notFound();
        }
        Condition owned = inCampaign(ownerId, campaignId);
        int total = dsl.fetchCount(CHARACTERS, owned);
        var items = dsl.selectFrom(CHARACTERS)
            .where(owned)
            .orderBy(CHARACTERS.UPDATED_AT.desc(), CHARACTERS.ID)
            .limit(size)
            .offset((long) page * size)
            .fetch(CharacterRepository::character);
        return new CharacterPage(items, page, size, total);
    }

    @Transactional
    Character create(UUID ownerId, UUID campaignId, CharacterCreateRequest request) {
        // Keep the campaign from being deleted between the ownership check and the insert.
        dsl.select(CAMPAIGNS.ID).from(CAMPAIGNS)
            .where(ownedCampaign(ownerId, campaignId))
            .forShare()
            .fetchOptional()
            .orElseThrow(CharacterRepository::notFound);
        return dsl.insertInto(CHARACTERS)
            .set(CHARACTERS.ID, UUID.randomUUID())
            .set(CHARACTERS.CAMPAIGN_ID, campaignId)
            .set(CHARACTERS.OWNER_ID, ownerId)
            .set(CHARACTERS.NAME, request.name)
            .set(CHARACTERS.ARCHETYPE, request.archetype)
            .set(CHARACTERS.CORE_IDENTITY, json(request.coreIdentity.normalized()))
            .set(CHARACTERS.VOICE_PROFILE, json(request.voiceProfile.normalized()))
            .set(CHARACTERS.SESSION_STATE, json(request.sessionState.normalized()))
            .returning()
            .fetchSingle(CharacterRepository::character);
    }

    Character get(UUID ownerId, UUID campaignId, UUID id) {
        return dsl.selectFrom(CHARACTERS)
            .where(ownedCharacter(ownerId, campaignId, id))
            .fetchOptional(CharacterRepository::character)
            .orElseThrow(CharacterRepository::notFound);
    }

    @Transactional
    Character update(UUID ownerId, UUID campaignId, UUID id, CharacterUpdateRequest request) {
        Condition owned = ownedCharacter(ownerId, campaignId, id);
        CharactersRecord updated = dsl.update(CHARACTERS)
            .set(CHARACTERS.NAME, request.name())
            .set(CHARACTERS.ARCHETYPE, request.archetype())
            .set(CHARACTERS.CORE_IDENTITY, json(request.coreIdentity().normalized()))
            .set(CHARACTERS.VOICE_PROFILE, json(request.voiceProfile().normalized()))
            .set(CHARACTERS.SESSION_STATE, json(request.sessionState().normalized()))
            .set(CHARACTERS.UPDATED_AT, currentOffsetDateTime())
            .set(CHARACTERS.VERSION, CHARACTERS.VERSION.plus(1))
            .where(owned)
            .and(CHARACTERS.VERSION.eq(request.version()))
            .returning()
            .fetchOne();
        if (updated != null) {
            return character(updated);
        }
        int currentVersion = dsl.select(CHARACTERS.VERSION)
            .from(CHARACTERS)
            .where(owned)
            .fetchOptional(CHARACTERS.VERSION)
            .orElseThrow(CharacterRepository::notFound);
        throw new PreconditionFailedException(currentVersion);
    }

    void delete(UUID ownerId, UUID campaignId, UUID id) {
        if (dsl.deleteFrom(CHARACTERS).where(ownedCharacter(ownerId, campaignId, id)).execute() == 0) {
            throw notFound();
        }
    }

    private static Condition ownedCampaign(UUID ownerId, UUID campaignId) {
        return CAMPAIGNS.ID.eq(campaignId).and(CAMPAIGNS.OWNER_ID.eq(ownerId));
    }

    private static Condition inCampaign(UUID ownerId, UUID campaignId) {
        return CHARACTERS.CAMPAIGN_ID.eq(campaignId).and(CHARACTERS.OWNER_ID.eq(ownerId));
    }

    private static Condition ownedCharacter(UUID ownerId, UUID campaignId, UUID id) {
        return inCampaign(ownerId, campaignId).and(CHARACTERS.ID.eq(id))
            .and(exists(selectOne().from(CAMPAIGNS).where(ownedCampaign(ownerId, campaignId))));
    }

    private static NoSuchElementException notFound() {
        return new NoSuchElementException("Character not found");
    }

    private static JSONB json(Object block) {
        return JSONB.valueOf(STORAGE.writeValueAsString(block));
    }

    private static Character character(CharactersRecord row) {
        return new Character(
            row.getId(), row.getCampaignId(), row.getName(), row.getArchetype(),
            STORAGE.readValue(row.getCoreIdentity().data(), CoreIdentity.class),
            STORAGE.readValue(row.getVoiceProfile().data(), VoiceProfile.class),
            STORAGE.readValue(row.getSessionState().data(), SessionState.class),
            row.getVersion(), row.getCreatedAt(), row.getUpdatedAt()
        );
    }
}
