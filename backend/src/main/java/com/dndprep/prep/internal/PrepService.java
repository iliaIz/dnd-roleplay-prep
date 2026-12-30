package com.dndprep.prep.internal;

import com.dndprep.prep.AnalysisAvailability;
import com.dndprep.prep.CoachFeedback;
import com.dndprep.prep.NewChallenge;
import com.dndprep.prep.PrepSession;
import com.dndprep.prep.PrepSessionAnalysisRequested;
import com.dndprep.prep.PrepSessionCommand;
import com.dndprep.prep.PrepSessionMode;
import com.dndprep.prep.PrepSessionPage;
import com.dndprep.prep.PrepSessionQuery;
import com.dndprep.prep.PrepSessionStatus;
import com.dndprep.prep.RoleplayChallenge;
import com.dndprep.prep.RoleplayChallengePage;
import com.dndprep.prep.RoleplayChallengeQuery;
import com.dndprep.prep.RoleplayChallengeStatus;
import com.dndprep.prep.SessionAnchors;
import com.dndprep.prep.Transcript;
import com.dndprep.prep.TranscriptTurn;
import com.dndprep.prep.TranscriptTurnInput;
import com.dndprep.prep.TranscriptTurnRole;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class PrepService implements PrepSessionQuery, PrepSessionCommand, RoleplayChallengeQuery {

    static final String LIVE_SCENE_PROMPT_VERSION = "post_scene_director_v1";
    static final String VOICE_LIVE_SCENE_PROMPT_VERSION = "live_scene_v1";

    private final PrepRepository repository;
    private final AnalysisAvailability availability;
    private final ApplicationEventPublisher events;

    PrepService(
        PrepRepository repository,
        AnalysisAvailability availability,
        ApplicationEventPublisher events
    ) {
        this.repository = repository;
        this.availability = availability;
        this.events = events;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PrepSessionPage list(UUID ownerId, UUID campaignId, UUID characterId, int page, int size) {
        return repository.listSessions(ownerId, campaignId, characterId, page, size);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PrepSession get(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId) {
        return repository.getSession(ownerId, campaignId, characterId, sessionId);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<PrepSessionQuery.OwnedSession> findOwnedSession(UUID ownerId, UUID sessionId) {
        return repository.findOwnedSession(ownerId, sessionId);
    }

    @Override
    @Transactional
    public PrepSession createLiveScene(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        List<TranscriptTurnInput> turns
    ) {
        Transcript transcript = transcript(turns);
        return repository.insertSession(
            ownerId,
            campaignId,
            characterId,
            PrepSessionMode.LIVE_SCENE,
            PrepSessionStatus.ACTIVE,
            LIVE_SCENE_PROMPT_VERSION,
            List.of(),
            transcript,
            null,
            SessionAnchors.empty(),
            null
        );
    }

    @Override
    @Transactional
    public PrepSession createVoiceScene(UUID ownerId, UUID campaignId, UUID characterId) {
        repository.requireCharacter(ownerId, campaignId, characterId);
        if (!availability.isAvailable()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI is not available");
        }
        return repository.insertSession(
            ownerId,
            campaignId,
            characterId,
            PrepSessionMode.LIVE_SCENE,
            PrepSessionStatus.ACTIVE,
            VOICE_LIVE_SCENE_PROMPT_VERSION,
            List.of(),
            Transcript.empty(),
            null,
            SessionAnchors.empty(),
            null
        );
    }

    @Override
    @Transactional
    public PrepSession saveVoiceSceneTranscript(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID sessionId,
        List<TranscriptTurnInput> turns,
        PrepSessionStatus status
    ) {
        if (status != PrepSessionStatus.ACTIVE && status != PrepSessionStatus.PAUSED) {
            throw new IllegalArgumentException("Voice transcript requires ACTIVE or PAUSED status");
        }
        PrepSession session = repository.getSessionForUpdate(ownerId, campaignId, characterId, sessionId);
        if (session.mode() != PrepSessionMode.LIVE_SCENE
            || !VOICE_LIVE_SCENE_PROMPT_VERSION.equals(session.promptVersion())
            || session.status() != PrepSessionStatus.ACTIVE) {
            throw new IllegalArgumentException("Voice transcript requires an ACTIVE voice session");
        }
        return repository.updateTranscript(
            sessionId,
            voiceTranscript(turns),
            status,
            null,
            session.sessionAnchors(),
            null,
            null
        );
    }

    @Override
    @Transactional
    public PrepSession finishVoiceScene(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID sessionId,
        List<TranscriptTurnInput> turns,
        PrepSessionStatus emptyStatus
    ) {
        if (emptyStatus != PrepSessionStatus.ACTIVE && emptyStatus != PrepSessionStatus.PAUSED) {
            throw new IllegalArgumentException("Voice scene end requires ACTIVE or PAUSED empty status");
        }
        PrepSession session = repository.getSessionForUpdate(ownerId, campaignId, characterId, sessionId);
        if (session.mode() != PrepSessionMode.LIVE_SCENE
            || !VOICE_LIVE_SCENE_PROMPT_VERSION.equals(session.promptVersion())
            || session.status() != PrepSessionStatus.ACTIVE) {
            throw new IllegalArgumentException("Voice scene end requires an ACTIVE voice session");
        }
        Transcript transcript = voiceTranscript(turns);
        if (transcript.turns().isEmpty()) {
            return repository.updateTranscript(
                sessionId,
                transcript,
                emptyStatus,
                null,
                session.sessionAnchors(),
                null,
                null
            );
        }
        PrepSession analyzing = repository.updateTranscript(
            sessionId,
            transcript,
            PrepSessionStatus.ANALYZING,
            null,
            session.sessionAnchors(),
            null,
            null
        );
        events.publishEvent(new PrepSessionAnalysisRequested(
            1,
            session.id(),
            characterId,
            campaignId,
            ownerId,
            Instant.now()
        ));
        return analyzing;
    }

    @Override
    @Transactional
    public PrepSession replaceTranscript(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID sessionId,
        List<TranscriptTurnInput> turns
    ) {
        PrepSession session = repository.getSessionForUpdate(ownerId, campaignId, characterId, sessionId);
        if (session.mode() != PrepSessionMode.LIVE_SCENE || session.status() != PrepSessionStatus.ACTIVE) {
            throw new IllegalArgumentException("Transcript can only be replaced for an ACTIVE LIVE_SCENE session");
        }
        Transcript transcript = transcript(turns);
        return repository.updateTranscript(
            sessionId,
            transcript,
            PrepSessionStatus.ACTIVE,
            null,
            session.sessionAnchors(),
            null,
            null
        );
    }

    @Override
    @Transactional
    public PrepSession markAnalyzing(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId) {
        PrepSession session = repository.getSessionForUpdate(ownerId, campaignId, characterId, sessionId);
        if (session.status() != PrepSessionStatus.ACTIVE
            && session.status() != PrepSessionStatus.PAUSED
            && session.status() != PrepSessionStatus.FAILED) {
            throw new IllegalArgumentException("Prep session cannot be analyzed in status " + session.status());
        }
        if (session.transcript().turns().isEmpty()) {
            throw new IllegalArgumentException("Transcript is empty");
        }
        if (!availability.isAvailable()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI is not available");
        }
        PrepSession analyzing = repository.updateStatus(sessionId, PrepSessionStatus.ANALYZING);
        events.publishEvent(new PrepSessionAnalysisRequested(
            1,
            session.id(),
            characterId,
            campaignId,
            ownerId,
            Instant.now()
        ));
        return analyzing;
    }

    @Override
    @Transactional
    public PrepSession createBlitzSession(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        String promptVersion,
        List<UUID> attachedLoreIds,
        String firstQuestion
    ) {
        if (firstQuestion == null || firstQuestion.isBlank()) {
            throw new IllegalArgumentException("First question is empty");
        }
        Transcript transcript = new Transcript(
            1,
            List.of(PrepRepository.turn(TranscriptTurnRole.DIRECTOR, firstQuestion.strip()))
        );
        return repository.insertSession(
            ownerId,
            campaignId,
            characterId,
            PrepSessionMode.BLITZ,
            PrepSessionStatus.ACTIVE,
            promptVersion,
            attachedLoreIds == null ? List.of() : List.copyOf(attachedLoreIds),
            transcript,
            null,
            SessionAnchors.empty(),
            null
        );
    }

    @Override
    @Transactional
    public PrepSession applyBlitzTurn(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID sessionId,
        String playerContent,
        String directorReply,
        boolean complete,
        SessionAnchors anchors
    ) {
        PrepSession session = repository.getSessionForUpdate(ownerId, campaignId, characterId, sessionId);
        if (session.mode() != PrepSessionMode.BLITZ || session.status() != PrepSessionStatus.ACTIVE) {
            throw new IllegalArgumentException("Blitz turn requires an ACTIVE BLITZ session");
        }
        List<TranscriptTurn> turns = new ArrayList<>(session.transcript().turns());
        OffsetDateTime now = PrepRepository.now();
        turns.add(new TranscriptTurn(TranscriptTurnRole.PLAYER, playerContent, now));
        turns.add(new TranscriptTurn(TranscriptTurnRole.DIRECTOR, directorReply, now));
        SessionAnchors savedAnchors = complete ? anchors : session.sessionAnchors();
        return repository.updateTranscript(
            sessionId,
            new Transcript(1, List.copyOf(turns)),
            complete ? PrepSessionStatus.COMPLETED : PrepSessionStatus.ACTIVE,
            complete ? now : null,
            savedAnchors,
            null,
            null
        );
    }

    @Override
    @Transactional
    public GeneratedChallenges createGeneratedChallenges(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        String promptVersion,
        List<UUID> attachedLoreIds,
        List<NewChallenge> challenges
    ) {
        if (challenges == null || challenges.isEmpty()) {
            throw new IllegalArgumentException("Challenges are empty");
        }
        OffsetDateTime now = PrepRepository.now();
        PrepSession session = repository.insertSession(
            ownerId,
            campaignId,
            characterId,
            PrepSessionMode.CHALLENGES,
            PrepSessionStatus.COMPLETED,
            promptVersion,
            attachedLoreIds == null ? List.of() : List.copyOf(attachedLoreIds),
            Transcript.empty(),
            null,
            SessionAnchors.empty(),
            now
        );
        List<RoleplayChallenge> created = repository.insertChallenges(session.id(), characterId, challenges);
        return new GeneratedChallenges(session.id(), List.copyOf(created));
    }

    @Override
    @Transactional
    public PrepSession completeAnalysis(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID sessionId,
        List<UUID> attachedLoreIds,
        CoachFeedback feedback
    ) {
        PrepSession session = repository.getSessionForUpdate(ownerId, campaignId, characterId, sessionId);
        if (session.status() == PrepSessionStatus.COMPLETED) {
            return session;
        }
        if (session.status() != PrepSessionStatus.ANALYZING && session.status() != PrepSessionStatus.FAILED) {
            throw new IllegalArgumentException("Prep session is not analyzing");
        }
        OffsetDateTime now = PrepRepository.now();
        PrepSession completed = repository.updateTranscript(
            sessionId,
            session.transcript(),
            PrepSessionStatus.COMPLETED,
            now,
            session.sessionAnchors(),
            feedback,
            attachedLoreIds == null ? List.of() : List.copyOf(attachedLoreIds)
        );
        repository.insertChallenges(sessionId, characterId, feedback.newChallenges());
        return completed;
    }

    @Override
    @Transactional
    public void failAnalysis(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId) {
        PrepSession session = repository.getSessionForUpdate(ownerId, campaignId, characterId, sessionId);
        if (session.status() == PrepSessionStatus.ANALYZING || session.status() == PrepSessionStatus.FAILED) {
            repository.failAnalysis(sessionId);
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RoleplayChallengePage listChallenges(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        RoleplayChallengeStatus status,
        int page,
        int size
    ) {
        return repository.listChallenges(ownerId, campaignId, characterId, status, page, size);
    }

    @Transactional
    public RoleplayChallenge updateChallengeStatus(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID challengeId,
        RoleplayChallengeStatus status
    ) {
        return repository.updateChallengeStatus(ownerId, campaignId, characterId, challengeId, status);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<RoleplayChallenge> activeByCharacter(UUID ownerId, UUID campaignId, UUID characterId) {
        return repository.activeChallenges(ownerId, campaignId, characterId);
    }

    private static Transcript voiceTranscript(List<TranscriptTurnInput> turns) {
        if (turns == null || turns.isEmpty()) {
            return Transcript.empty();
        }
        if (turns.size() > 200) {
            throw new IllegalArgumentException("Transcript must contain 1 to 200 turns");
        }
        OffsetDateTime now = PrepRepository.now();
        List<TranscriptTurn> stored = new ArrayList<>(turns.size());
        for (TranscriptTurnInput turn : turns) {
            if (turn == null || turn.role() == null || turn.content() == null || turn.content().isBlank()) {
                throw new IllegalArgumentException("Transcript turn is invalid");
            }
            stored.add(new TranscriptTurn(turn.role(), turn.content(), now));
        }
        return new Transcript(1, List.copyOf(stored));
    }

    private static Transcript transcript(List<TranscriptTurnInput> turns) {
        if (turns == null || turns.isEmpty() || turns.size() > 200) {
            throw new IllegalArgumentException("Transcript must contain 1 to 200 turns");
        }
        OffsetDateTime now = PrepRepository.now();
        List<TranscriptTurn> stored = new ArrayList<>(turns.size());
        for (TranscriptTurnInput turn : turns) {
            if (turn == null || turn.role() == null || turn.content() == null || turn.content().isBlank()) {
                throw new IllegalArgumentException("Transcript turn is invalid");
            }
            stored.add(new TranscriptTurn(turn.role(), turn.content(), now));
        }
        return new Transcript(1, List.copyOf(stored));
    }
}
