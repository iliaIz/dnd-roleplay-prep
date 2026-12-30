package com.dndprep.prep.internal;

import static com.dndprep.shared.jooq.generated.campaign.tables.Campaigns.CAMPAIGNS;
import static com.dndprep.shared.jooq.generated.character.tables.Characters.CHARACTERS;
import static com.dndprep.shared.jooq.generated.prep.tables.PrepSessions.PREP_SESSIONS;
import static com.dndprep.shared.jooq.generated.prep.tables.RoleplayChallenges.ROLEPLAY_CHALLENGES;
import static org.jooq.impl.DSL.currentOffsetDateTime;
import static org.jooq.impl.DSL.exists;
import static org.jooq.impl.DSL.selectOne;

import com.dndprep.prep.CoachFeedback;
import com.dndprep.prep.NewChallenge;
import com.dndprep.prep.PrepSession;
import com.dndprep.prep.PrepSessionMode;
import com.dndprep.prep.PrepSessionPage;
import com.dndprep.prep.PrepSessionQuery;
import com.dndprep.prep.PrepSessionStatus;
import com.dndprep.prep.RoleplayChallenge;
import com.dndprep.prep.RoleplayChallengePage;
import com.dndprep.prep.RoleplayChallengeStatus;
import com.dndprep.prep.SessionAnchors;
import com.dndprep.prep.Transcript;
import com.dndprep.prep.TranscriptTurn;
import com.dndprep.prep.TranscriptTurnRole;
import com.dndprep.shared.jooq.generated.prep.tables.records.PrepSessionsRecord;
import com.dndprep.shared.jooq.generated.prep.tables.records.RoleplayChallengesRecord;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PrepRepository {

    private static final JsonMapper STORAGE = JsonMapper.builder()
        .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
        .build();

    private final DSLContext dsl;

    PrepRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    boolean ownsCharacter(UUID ownerId, UUID campaignId, UUID characterId) {
        return dsl.fetchExists(
            CHARACTERS.join(CAMPAIGNS).on(CAMPAIGNS.ID.eq(CHARACTERS.CAMPAIGN_ID)),
            characterOwned(ownerId, campaignId, characterId)
        );
    }

    void requireCharacter(UUID ownerId, UUID campaignId, UUID characterId) {
        if (!ownsCharacter(ownerId, campaignId, characterId)) {
            throw new NoSuchElementException("Character not found");
        }
    }

    void lockCharacter(UUID ownerId, UUID campaignId, UUID characterId) {
        dsl.select(CHARACTERS.ID)
            .from(CHARACTERS)
            .join(CAMPAIGNS).on(CAMPAIGNS.ID.eq(CHARACTERS.CAMPAIGN_ID))
            .where(characterOwned(ownerId, campaignId, characterId))
            .forShare()
            .fetchOptional()
            .orElseThrow(() -> new NoSuchElementException("Character not found"));
    }

    PrepSessionPage listSessions(UUID ownerId, UUID campaignId, UUID characterId, int page, int size) {
        requireCharacter(ownerId, campaignId, characterId);
        Condition owned = PREP_SESSIONS.OWNER_ID.eq(ownerId)
            .and(PREP_SESSIONS.CHARACTER_ID.eq(characterId));
        int total = dsl.fetchCount(PREP_SESSIONS, owned);
        var items = dsl.selectFrom(PREP_SESSIONS)
            .where(owned)
            .orderBy(PREP_SESSIONS.CREATED_AT.desc(), PREP_SESSIONS.ID.asc())
            .limit(size)
            .offset((long) page * size)
            .fetch(PrepRepository::session);
        return new PrepSessionPage(items, page, size, total);
    }

    PrepSession getSession(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId) {
        return dsl.selectFrom(PREP_SESSIONS)
            .where(sessionOwned(ownerId, campaignId, characterId, sessionId))
            .fetchOptional(PrepRepository::session)
            .orElseThrow(() -> new NoSuchElementException("Prep session not found"));
    }

    Optional<PrepSessionQuery.OwnedSession> findOwnedSession(UUID ownerId, UUID sessionId) {
        return dsl.select(PREP_SESSIONS.asterisk(), CHARACTERS.CAMPAIGN_ID)
            .from(PREP_SESSIONS)
            .join(CHARACTERS).on(CHARACTERS.ID.eq(PREP_SESSIONS.CHARACTER_ID))
            .join(CAMPAIGNS).on(CAMPAIGNS.ID.eq(CHARACTERS.CAMPAIGN_ID))
            .where(PREP_SESSIONS.ID.eq(sessionId)
                .and(PREP_SESSIONS.OWNER_ID.eq(ownerId))
                .and(CHARACTERS.OWNER_ID.eq(ownerId))
                .and(CAMPAIGNS.OWNER_ID.eq(ownerId)))
            .fetchOptional()
            .map(row -> new PrepSessionQuery.OwnedSession(
                session(row.into(PREP_SESSIONS)),
                row.get(CHARACTERS.CAMPAIGN_ID)
            ));
    }

    PrepSession getSessionForUpdate(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId) {
        return dsl.selectFrom(PREP_SESSIONS)
            .where(sessionOwned(ownerId, campaignId, characterId, sessionId))
            .forUpdate()
            .fetchOptional(PrepRepository::session)
            .orElseThrow(() -> new NoSuchElementException("Prep session not found"));
    }

    PrepSession insertSession(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        PrepSessionMode mode,
        PrepSessionStatus status,
        String promptVersion,
        List<UUID> attachedLoreIds,
        Transcript transcript,
        @Nullable CoachFeedback feedback,
        SessionAnchors anchors,
        @Nullable OffsetDateTime completedAt
    ) {
        lockCharacter(ownerId, campaignId, characterId);
        var insert = dsl.insertInto(PREP_SESSIONS)
            .set(PREP_SESSIONS.ID, UUID.randomUUID())
            .set(PREP_SESSIONS.CHARACTER_ID, characterId)
            .set(PREP_SESSIONS.OWNER_ID, ownerId)
            .set(PREP_SESSIONS.MODE, mode.name())
            .set(PREP_SESSIONS.STATUS, status.name())
            .set(PREP_SESSIONS.ATTACHED_LORE_IDS, attachedLoreIds.toArray(UUID[]::new))
            .set(PREP_SESSIONS.PROMPT_VERSION, promptVersion)
            .set(PREP_SESSIONS.TRANSCRIPT, json(transcript))
            .set(PREP_SESSIONS.SESSION_ANCHORS, json(anchors));
        if (feedback != null) {
            insert.set(PREP_SESSIONS.COACH_FEEDBACK, json(feedback));
        } else {
            insert.setNull(PREP_SESSIONS.COACH_FEEDBACK);
        }
        if (completedAt != null) {
            insert.set(PREP_SESSIONS.COMPLETED_AT, completedAt);
        } else {
            insert.setNull(PREP_SESSIONS.COMPLETED_AT);
        }
        return insert.returning().fetchSingle(PrepRepository::session);
    }

    PrepSession updateTranscript(
        UUID sessionId,
        Transcript transcript,
        PrepSessionStatus status,
        @Nullable OffsetDateTime completedAt,
        SessionAnchors anchors,
        @Nullable CoachFeedback feedback,
        @Nullable List<UUID> attachedLoreIds
    ) {
        var update = dsl.update(PREP_SESSIONS)
            .set(PREP_SESSIONS.TRANSCRIPT, json(transcript))
            .set(PREP_SESSIONS.STATUS, status.name())
            .set(PREP_SESSIONS.SESSION_ANCHORS, json(anchors));
        if (completedAt != null) {
            update = update.set(PREP_SESSIONS.COMPLETED_AT, completedAt);
        } else {
            update = update.set(PREP_SESSIONS.COMPLETED_AT, (OffsetDateTime) null);
        }
        if (feedback != null) {
            update = update.set(PREP_SESSIONS.COACH_FEEDBACK, json(feedback));
        }
        if (attachedLoreIds != null) {
            update = update.set(PREP_SESSIONS.ATTACHED_LORE_IDS, attachedLoreIds.toArray(UUID[]::new));
        }
        return update
            .set(PREP_SESSIONS.UPDATED_AT, currentOffsetDateTime())
            .where(PREP_SESSIONS.ID.eq(sessionId))
            .returning()
            .fetchSingle(PrepRepository::session);
    }

    PrepSession updateStatus(UUID sessionId, PrepSessionStatus status) {
        return dsl.update(PREP_SESSIONS)
            .set(PREP_SESSIONS.STATUS, status.name())
            .set(PREP_SESSIONS.UPDATED_AT, currentOffsetDateTime())
            .where(PREP_SESSIONS.ID.eq(sessionId))
            .returning()
            .fetchSingle(PrepRepository::session);
    }

    void failAnalysis(UUID sessionId) {
        dsl.update(PREP_SESSIONS)
            .set(PREP_SESSIONS.STATUS, PrepSessionStatus.FAILED.name())
            .set(PREP_SESSIONS.UPDATED_AT, currentOffsetDateTime())
            .where(PREP_SESSIONS.ID.eq(sessionId))
            .and(PREP_SESSIONS.STATUS.in(PrepSessionStatus.ANALYZING.name(), PrepSessionStatus.FAILED.name()))
            .execute();
    }

    RoleplayChallengePage listChallenges(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        @Nullable RoleplayChallengeStatus status,
        int page,
        int size
    ) {
        requireCharacter(ownerId, campaignId, characterId);
        Condition owned = ROLEPLAY_CHALLENGES.CHARACTER_ID.eq(characterId);
        if (status != null) {
            owned = owned.and(ROLEPLAY_CHALLENGES.STATUS.eq(status.name()));
        }
        int total = dsl.fetchCount(ROLEPLAY_CHALLENGES, owned);
        var items = dsl.selectFrom(ROLEPLAY_CHALLENGES)
            .where(owned)
            .orderBy(ROLEPLAY_CHALLENGES.CREATED_AT.desc(), ROLEPLAY_CHALLENGES.ID.asc())
            .limit(size)
            .offset((long) page * size)
            .fetch(PrepRepository::challenge);
        return new RoleplayChallengePage(items, page, size, total);
    }

    List<RoleplayChallenge> activeChallenges(UUID ownerId, UUID campaignId, UUID characterId) {
        return dsl.selectFrom(ROLEPLAY_CHALLENGES)
            .where(challengeOwned(ownerId, campaignId, characterId))
            .and(ROLEPLAY_CHALLENGES.STATUS.eq(RoleplayChallengeStatus.ACTIVE.name()))
            .orderBy(ROLEPLAY_CHALLENGES.CREATED_AT.desc(), ROLEPLAY_CHALLENGES.ID.asc())
            .fetch(PrepRepository::challenge);
    }

    RoleplayChallenge updateChallengeStatus(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID challengeId,
        RoleplayChallengeStatus status
    ) {
        return dsl.update(ROLEPLAY_CHALLENGES)
            .set(ROLEPLAY_CHALLENGES.STATUS, status.name())
            .set(ROLEPLAY_CHALLENGES.UPDATED_AT, currentOffsetDateTime())
            .where(challengeOwned(ownerId, campaignId, characterId))
            .and(ROLEPLAY_CHALLENGES.ID.eq(challengeId))
            .returning()
            .fetchOptional(PrepRepository::challenge)
            .orElseThrow(() -> new NoSuchElementException("Roleplay challenge not found"));
    }

    List<RoleplayChallenge> insertChallenges(UUID sessionId, UUID characterId, List<NewChallenge> challenges) {
        List<RoleplayChallenge> created = new ArrayList<>(challenges.size());
        for (NewChallenge challenge : challenges) {
            RoleplayChallengesRecord row = dsl.insertInto(ROLEPLAY_CHALLENGES)
                .set(ROLEPLAY_CHALLENGES.ID, UUID.randomUUID())
                .set(ROLEPLAY_CHALLENGES.CHARACTER_ID, characterId)
                .set(ROLEPLAY_CHALLENGES.SOURCE_SESSION_ID, sessionId)
                .set(ROLEPLAY_CHALLENGES.TITLE, challenge.title())
                .set(ROLEPLAY_CHALLENGES.TRIGGER_CUE, challenge.triggerCue())
                .set(ROLEPLAY_CHALLENGES.STATUS, RoleplayChallengeStatus.ACTIVE.name())
                .returning()
                .fetchSingle();
            created.add(challenge(row));
        }
        return created;
    }

    private static Condition characterOwned(UUID ownerId, UUID campaignId, UUID characterId) {
        return CHARACTERS.ID.eq(characterId)
            .and(CHARACTERS.CAMPAIGN_ID.eq(campaignId))
            .and(CHARACTERS.OWNER_ID.eq(ownerId))
            .and(exists(selectOne().from(CAMPAIGNS)
                .where(CAMPAIGNS.ID.eq(campaignId).and(CAMPAIGNS.OWNER_ID.eq(ownerId)))));
    }

    private static Condition sessionOwned(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId) {
        return PREP_SESSIONS.ID.eq(sessionId)
            .and(PREP_SESSIONS.OWNER_ID.eq(ownerId))
            .and(PREP_SESSIONS.CHARACTER_ID.eq(characterId))
            .and(exists(selectOne().from(CHARACTERS)
                .join(CAMPAIGNS).on(CAMPAIGNS.ID.eq(CHARACTERS.CAMPAIGN_ID))
                .where(CHARACTERS.ID.eq(characterId)
                    .and(CHARACTERS.CAMPAIGN_ID.eq(campaignId))
                    .and(CHARACTERS.OWNER_ID.eq(ownerId))
                    .and(CAMPAIGNS.OWNER_ID.eq(ownerId)))));
    }

    private static Condition challengeOwned(UUID ownerId, UUID campaignId, UUID characterId) {
        return ROLEPLAY_CHALLENGES.CHARACTER_ID.eq(characterId)
            .and(exists(selectOne().from(CHARACTERS)
                .join(CAMPAIGNS).on(CAMPAIGNS.ID.eq(CHARACTERS.CAMPAIGN_ID))
                .where(CHARACTERS.ID.eq(characterId)
                    .and(CHARACTERS.CAMPAIGN_ID.eq(campaignId))
                    .and(CHARACTERS.OWNER_ID.eq(ownerId))
                    .and(CAMPAIGNS.OWNER_ID.eq(ownerId)))));
    }

    private static JSONB json(Object value) {
        return JSONB.valueOf(STORAGE.writeValueAsString(value));
    }

    private static PrepSession session(PrepSessionsRecord row) {
        CoachFeedback feedback = row.getCoachFeedback() == null
            ? null
            : STORAGE.readValue(row.getCoachFeedback().data(), CoachFeedback.class);
        UUID[] loreIds = row.getAttachedLoreIds();
        return new PrepSession(
            row.getId(),
            row.getCharacterId(),
            PrepSessionMode.valueOf(row.getMode()),
            PrepSessionStatus.valueOf(row.getStatus()),
            row.getPromptVersion(),
            loreIds == null ? List.of() : List.copyOf(Arrays.asList(loreIds)),
            STORAGE.readValue(row.getTranscript().data(), Transcript.class),
            feedback,
            STORAGE.readValue(row.getSessionAnchors().data(), SessionAnchors.class),
            row.getStartedAt(),
            row.getCompletedAt(),
            row.getCreatedAt(),
            row.getUpdatedAt()
        );
    }

    private static RoleplayChallenge challenge(RoleplayChallengesRecord row) {
        return new RoleplayChallenge(
            row.getId(),
            row.getCharacterId(),
            row.getSourceSessionId(),
            row.getTitle(),
            row.getTriggerCue(),
            RoleplayChallengeStatus.valueOf(row.getStatus()),
            row.getCreatedAt(),
            row.getUpdatedAt()
        );
    }

    static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    static TranscriptTurn turn(TranscriptTurnRole role, String content) {
        return new TranscriptTurn(role, content, now());
    }
}
