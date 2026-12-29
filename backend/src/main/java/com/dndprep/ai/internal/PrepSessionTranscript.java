package com.dndprep.ai.internal;

import com.dndprep.prep.TranscriptTurn;
import com.dndprep.prep.TranscriptTurnRole;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

final class PrepSessionTranscript {

    private PrepSessionTranscript() {}

    static TranscriptTurn turn(TranscriptTurnRole role, String content) {
        return new TranscriptTurn(role, content, OffsetDateTime.now(ZoneOffset.UTC));
    }
}
