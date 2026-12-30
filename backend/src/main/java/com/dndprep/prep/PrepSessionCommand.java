package com.dndprep.prep;

import java.util.List;
import java.util.UUID;

public interface PrepSessionCommand {

    PrepSession createLiveScene(
        UUID ownerId, UUID campaignId, UUID characterId, List<TranscriptTurnInput> turns
    );

    PrepSession createVoiceScene(UUID ownerId, UUID campaignId, UUID characterId);

    PrepSession saveVoiceSceneTranscript(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID sessionId,
        List<TranscriptTurnInput> turns,
        PrepSessionStatus status
    );

    PrepSession replaceTranscript(
        UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId, List<TranscriptTurnInput> turns
    );

    PrepSession finishVoiceScene(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID sessionId,
        List<TranscriptTurnInput> turns,
        PrepSessionStatus emptyStatus
    );

    PrepSession markAnalyzing(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId);

    PrepSession createBlitzSession(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        String promptVersion,
        List<UUID> attachedLoreIds,
        String firstQuestion
    );

    PrepSession applyBlitzTurn(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID sessionId,
        String playerContent,
        String directorReply,
        boolean complete,
        SessionAnchors anchors
    );

    GeneratedChallenges createGeneratedChallenges(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        String promptVersion,
        List<UUID> attachedLoreIds,
        List<NewChallenge> challenges
    );

    PrepSession completeAnalysis(
        UUID ownerId,
        UUID campaignId,
        UUID characterId,
        UUID sessionId,
        List<UUID> attachedLoreIds,
        CoachFeedback feedback
    );

    void failAnalysis(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId);

    record GeneratedChallenges(UUID sessionId, List<RoleplayChallenge> challenges) {}
}
