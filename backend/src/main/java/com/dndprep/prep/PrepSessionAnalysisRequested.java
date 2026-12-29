package com.dndprep.prep;

import java.time.Instant;
import java.util.UUID;

public record PrepSessionAnalysisRequested(
    int eventVersion,
    UUID sessionId,
    UUID characterId,
    UUID campaignId,
    UUID ownerId,
    Instant occurredAt
) {}
