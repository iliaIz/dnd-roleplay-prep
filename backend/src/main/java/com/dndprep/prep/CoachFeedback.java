package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(requiredProperties = {
    "schemaVersion", "inCharacterHits", "outOfCharacterBreaks", "suggestedStateUpdates", "newChallenges"
})
public record CoachFeedback(
    @Schema(minimum = "1", maximum = "1") int schemaVersion,
    List<InCharacterHit> inCharacterHits,
    List<OutOfCharacterBreak> outOfCharacterBreaks,
    SuggestedStateUpdates suggestedStateUpdates,
    List<NewChallenge> newChallenges
) {}
